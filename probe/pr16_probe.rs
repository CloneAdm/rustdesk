// Throwaway probe for rustdesk-org/arboard#16 review. Uses only arboard's public API
// plus raw Win32 calls, so the same file builds against master and the PR head.
use arboard::{Clipboard, ClipboardData, ClipboardFormat, ImageData};
use image::ImageEncoder;
use std::borrow::Cow;

#[link(name = "user32")]
extern "system" {
	fn GetGuiResources(h: isize, flags: u32) -> u32;
	fn OpenClipboard(hwnd: isize) -> i32;
	fn CloseClipboard() -> i32;
	fn EmptyClipboard() -> i32;
	fn EnumClipboardFormats(f: u32) -> u32;
	fn GetClipboardFormatNameW(f: u32, buf: *mut u16, n: i32) -> i32;
	fn IsClipboardFormatAvailable(f: u32) -> i32;
	fn GetClipboardData(f: u32) -> isize;
	fn SetClipboardData(f: u32, h: isize) -> isize;
	fn RegisterClipboardFormatW(name: *const u16) -> u32;
}
#[link(name = "kernel32")]
extern "system" {
	fn GetCurrentProcess() -> isize;
	fn GlobalLock(h: isize) -> *mut u8;
	fn GlobalUnlock(h: isize) -> i32;
	fn GlobalSize(h: isize) -> usize;
	fn GlobalAlloc(flags: u32, n: usize) -> isize;
	fn K32GetProcessMemoryInfo(p: isize, c: *mut Pmc, cb: u32) -> i32;
}
#[repr(C)]
#[derive(Default)]
struct Pmc {
	cb: u32,
	page_fault_count: u32,
	peak_ws: usize,
	ws: usize,
	qpp: usize,
	qp: usize,
	qpnp: usize,
	qnp: usize,
	pagefile: usize,
	peak_pagefile: usize,
	private: usize,
}

fn gdi_user() -> (u32, u32) {
	unsafe { (GetGuiResources(GetCurrentProcess(), 0), GetGuiResources(GetCurrentProcess(), 1)) }
}
fn private_mb() -> usize {
	let mut p = Pmc::default();
	p.cb = std::mem::size_of::<Pmc>() as u32;
	unsafe { K32GetProcessMemoryInfo(GetCurrentProcess(), &mut p, p.cb) };
	p.private / (1024 * 1024)
}
fn open() {
	for _ in 0..100 {
		if unsafe { OpenClipboard(0) } != 0 {
			return;
		}
		std::thread::sleep(std::time::Duration::from_millis(20));
	}
	panic!("OpenClipboard failed");
}
fn reg(name: &str) -> u32 {
	let w: Vec<u16> = name.encode_utf16().chain(Some(0)).collect();
	unsafe { RegisterClipboardFormatW(w.as_ptr()) }
}
fn fmt_name(f: u32) -> String {
	match f {
		1 => "CF_TEXT".into(),
		2 => "CF_BITMAP".into(),
		3 => "CF_METAFILEPICT".into(),
		7 => "CF_OEMTEXT".into(),
		8 => "CF_DIB".into(),
		9 => "CF_PALETTE".into(),
		13 => "CF_UNICODETEXT".into(),
		14 => "CF_ENHMETAFILE".into(),
		16 => "CF_LOCALE".into(),
		17 => "CF_DIBV5".into(),
		_ => {
			let mut buf = [0u16; 256];
			let n = unsafe { GetClipboardFormatNameW(f, buf.as_mut_ptr(), 256) };
			format!("\"{}\"", String::from_utf16_lossy(&buf[..n.max(0) as usize]))
		}
	}
}
fn dump_formats(tag: &str) {
	open();
	let mut f = 0;
	let mut out = Vec::new();
	loop {
		f = unsafe { EnumClipboardFormats(f) };
		if f == 0 {
			break;
		}
		let mut s = format!("{}({})", fmt_name(f), f);
		if f == 8 || f == 17 {
			let h = unsafe { GetClipboardData(f) };
			if h != 0 {
				unsafe {
					let p = GlobalLock(h);
					let sz = GlobalSize(h);
					let rd32 = |o: usize| u32::from_le_bytes([*p.add(o), *p.add(o + 1), *p.add(o + 2), *p.add(o + 3)]);
					let bpp = u16::from_le_bytes([*p.add(14), *p.add(15)]);
					s += &format!(
						"[hdr={} {}x{} {}bpp comp={} size={}]",
						rd32(0),
						rd32(4) as i32,
						rd32(8) as i32,
						bpp,
						rd32(16),
						sz
					);
					GlobalUnlock(h);
				}
			}
		}
		out.push(s);
	}
	unsafe { CloseClipboard() };
	println!("{tag} formats: {}", out.join(", "));
}

fn img(w: usize, h: usize, transparent_right: bool) -> Vec<u8> {
	let mut v = Vec::with_capacity(w * h * 4);
	for _y in 0..h {
		for x in 0..w {
			if x < w / 2 {
				v.extend_from_slice(&[255, 0, 0, 255]);
			} else if transparent_right {
				v.extend_from_slice(&[0, 0, 0, 0]);
			} else {
				v.extend_from_slice(&[0, 0, 255, 255]);
			}
		}
	}
	v
}
fn png_of(w: usize, h: usize, bytes: &[u8]) -> Vec<u8> {
	let mut buf = Vec::new();
	image::codecs::png::PngEncoder::new(&mut buf)
		.write_image(bytes, w as u32, h as u32, image::ExtendedColorType::Rgba8)
		.unwrap();
	buf
}
fn px(bytes: &[u8], w: usize, x: usize, y: usize) -> String {
	let i = (y * w + x) * 4;
	format!("rgba({},{},{},{})", bytes[i], bytes[i + 1], bytes[i + 2], bytes[i + 3])
}
fn describe(data: &[ClipboardData]) -> String {
	data.iter()
		.map(|d| match d {
			ClipboardData::Image(ImageData::Rgba(r)) if r.width > 48 => format!(
				"Rgba {}x{} px16={} px48={}",
				r.width,
				r.height,
				px(&r.bytes, r.width, 16, 16),
				px(&r.bytes, r.width, 48, 16)
			),
			ClipboardData::Image(ImageData::Rgba(r)) => format!("Rgba {}x{} {:?}", r.width, r.height, r.bytes.as_ref()),
			ClipboardData::Image(ImageData::Png(p)) => format!("Png {} bytes", p.len()),
			ClipboardData::None => "None".into(),
			other => format!("{:?}", std::mem::discriminant(other)),
		})
		.collect::<Vec<_>>()
		.join(" | ")
}

fn seed_img(w: usize, h: usize, seed: u32) -> Vec<u8> {
	let a = [(seed * 37 % 256) as u8, 200, 50, 255];
	let b = [20, (seed * 91 % 256) as u8, 220, 255];
	let mut v = Vec::with_capacity(w * h * 4);
	for _y in 0..h {
		for x in 0..w {
			v.extend_from_slice(if x < w / 2 { &a } else { &b });
		}
	}
	v
}
fn dib24(w: usize, h: usize, rgba: &[u8]) -> Vec<u8> {
	let stride = (w * 3 + 3) & !3;
	let mut dib = Vec::new();
	for v in [40u32, w as u32, h as u32] {
		dib.extend_from_slice(&v.to_le_bytes());
	}
	dib.extend_from_slice(&1u16.to_le_bytes());
	dib.extend_from_slice(&24u16.to_le_bytes());
	for v in [0u32, (stride * h) as u32, 0, 0, 0, 0] {
		dib.extend_from_slice(&v.to_le_bytes());
	}
	for y in (0..h).rev() {
		let mut row = Vec::with_capacity(stride);
		for x in 0..w {
			let i = (y * w + x) * 4;
			row.extend_from_slice(&[rgba[i + 2], rgba[i + 1], rgba[i]]);
		}
		row.resize(stride, 0);
		dib.extend_from_slice(&row);
	}
	dib
}
fn place(items: &[(u32, Vec<u8>)]) {
	open();
	unsafe {
		EmptyClipboard();
		for (f, data) in items {
			let hg = GlobalAlloc(0x0042, data.len());
			let p = GlobalLock(hg);
			std::ptr::copy_nonoverlapping(data.as_ptr(), p, data.len());
			GlobalUnlock(hg);
			if SetClipboardData(*f, hg) == 0 {
				println!("SetClipboardData({f}) failed");
			}
		}
		CloseClipboard();
	}
}

fn main() {
	let args: Vec<String> = std::env::args().collect();
	let mut cb = Clipboard::new().unwrap();
	let (w, h) = (64usize, 32usize);
	match args[1].as_str() {
		"set" => {
			let opaque = img(w, h, false);
			let rgba = || ClipboardData::Image(ImageData::rgba(w, h, Cow::Owned(opaque.clone())));
			let png = || ClipboardData::Image(ImageData::png(Cow::Owned(png_of(w, h, &opaque))));
			let r = match args[2].as_str() {
				"rgba" => cb.set_formats(&[rgba()]),
				"png" => cb.set_formats(&[png()]),
				"both" => cb.set_formats(&[rgba(), png()]),
				"transparent" => {
					cb.set_formats(&[ClipboardData::Image(ImageData::rgba(w, h, Cow::Owned(img(w, h, true))))])
				}
				_ => unreachable!(),
			};
			println!("set {} -> {:?}", args[2], r);
			dump_formats("after set");
		}
		"get" => {
			let r = cb.get_formats(&[ClipboardFormat::ImageRgba, ClipboardFormat::ImagePng]);
			match r {
				Ok(d) => println!("arboard get_formats(ImageRgba, ImagePng): {}", describe(&d)),
				Err(e) => println!("arboard get_formats error: {e:?}"),
			}
		}
		"dibonly" => {
			// 3x2 24-bit bottom-up BI_RGB DIB: row stride 12 (9 + 3 pad).
			let mut dib = Vec::new();
			for v in [40u32, 3, 2] {
				dib.extend_from_slice(&v.to_le_bytes());
			}
			dib.extend_from_slice(&1u16.to_le_bytes());
			dib.extend_from_slice(&24u16.to_le_bytes());
			for v in [0u32, 24, 0, 0, 0, 0] {
				dib.extend_from_slice(&v.to_le_bytes());
			}
			// bottom row: white, black, gray; top row: red, green, blue (BGR)
			dib.extend_from_slice(&[255, 255, 255, 0, 0, 0, 128, 128, 128, 0, 0, 0]);
			dib.extend_from_slice(&[0, 0, 255, 0, 255, 0, 255, 0, 0, 0, 0, 0]);
			open();
			unsafe {
				EmptyClipboard();
				let hg = GlobalAlloc(0x0042, dib.len());
				let p = GlobalLock(hg);
				std::ptr::copy_nonoverlapping(dib.as_ptr(), p, dib.len());
				GlobalUnlock(hg);
				let ok = SetClipboardData(8, hg);
				CloseClipboard();
				println!("placed only CF_DIB: {}", ok != 0);
			}
			println!("IsClipboardFormatAvailable(CF_DIBV5) = {}", unsafe { IsClipboardFormatAvailable(17) });
			dump_formats("dibonly");
			let r = cb.get_formats(&[ClipboardFormat::ImageRgba]);
			match r {
				Ok(d) => println!("arboard get ImageRgba: {}", describe(&d)),
				Err(e) => println!("arboard get error: {e:?}"),
			}
		}
		"pngonly" => {
			let png = png_of(w, h, &img(w, h, false));
			let f = reg("PNG");
			open();
			unsafe {
				EmptyClipboard();
				let hg = GlobalAlloc(0x0042, png.len());
				let p = GlobalLock(hg);
				std::ptr::copy_nonoverlapping(png.as_ptr(), p, png.len());
				GlobalUnlock(hg);
				SetClipboardData(f, hg);
				CloseClipboard();
			}
			dump_formats("native-PNG-only");
			match cb.get_formats(&[ClipboardFormat::ImageRgba, ClipboardFormat::ImagePng]) {
				Ok(d) => println!("arboard get_formats(ImageRgba, ImagePng): {}", describe(&d)),
				Err(e) => println!("arboard get_formats error: {e:?}"),
			}
		}
		"leak" => {
			let (lw, lh) = (1920usize, 1080usize);
			cb.set_formats(&[ClipboardData::Image(ImageData::rgba(lw, lh, Cow::Owned(img(lw, lh, false))))])
				.unwrap();
			let (g0, u0) = gdi_user();
			let m0 = private_mb();
			let n = 100;
			let mut ok = 0;
			for _ in 0..n {
				if let Ok(d) = cb.get_formats(&[ClipboardFormat::ImageRgba]) {
					if matches!(d.first(), Some(ClipboardData::Image(ImageData::Rgba(_)))) {
						ok += 1;
					}
				}
			}
			let (g1, u1) = gdi_user();
			let m1 = private_mb();
			println!(
				"leak: {ok}/{n} reads of 1920x1080 ImageRgba; GDI objects {g0} -> {g1} (delta {}), USER objects {u0} -> {u1}, private MB {m0} -> {m1}",
				g1 as i64 - g0 as i64
			);
		}
		"dump" => dump_formats(&args[2]),
		"bomb" => {
			let png = std::fs::read(&args[2]).unwrap();
			let r = cb.set_formats(&[ClipboardData::Image(ImageData::png(Cow::Owned(png)))]);
			println!("set_formats([Png bomb]) -> {r:?}");
			dump_formats("after bomb");
		}
		"place-snip" | "place-png" => {
			let seed: u32 = args[2].parse().unwrap();
			let rgba = seed_img(w, h, seed);
			let png = png_of(w, h, &rgba);
			std::fs::write(&args[3], &png).unwrap();
			let mut items = vec![(reg("PNG"), png)];
			if args[1] == "place-snip" {
				items.push((8, dib24(w, h, &rgba)));
			}
			place(&items);
		}
		_ => unreachable!(),
	}
}
