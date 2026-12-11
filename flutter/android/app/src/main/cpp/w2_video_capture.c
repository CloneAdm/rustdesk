#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/videodev2.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>

enum {
    MAX_CAPTURE_WIDTH = 640,
    DISPLAY_WIDTH = 1920,
    DISPLAY_HEIGHT = 1080,
    BUFFER_COUNT = 4,
    // Start VDIN instance 1 and capture the composed video and UI planes.
    W2_POSTBLEND_INPUT = 0x11000001,
};

struct mapped_buffer {
    void *pixels;
    size_t length;
};

struct capture {
    int fd;
    int streaming;
    int width;
    int height;
    struct mapped_buffer buffers[BUFFER_COUNT];
};

static void close_capture(struct capture *capture) {
    if (!capture) return;
    if (capture->streaming) {
        int type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
        ioctl(capture->fd, VIDIOC_STREAMOFF, &type);
    }
    for (unsigned i = 0; i < BUFFER_COUNT; ++i) {
        if (capture->buffers[i].length != 0) {
            munmap(capture->buffers[i].pixels, capture->buffers[i].length);
        }
    }
    close(capture->fd);
    free(capture);
}

static int configure_capture(struct capture *capture, int fps) {
    int fd = capture->fd;
    unsigned input = W2_POSTBLEND_INPUT;
    struct v4l2_streamparm rate = { .type = V4L2_BUF_TYPE_VIDEO_CAPTURE };
    rate.parm.capture.timeperframe.numerator = 1;
    rate.parm.capture.timeperframe.denominator = fps;
    struct v4l2_format format = { .type = V4L2_BUF_TYPE_VIDEO_CAPTURE };
    format.fmt.pix.width = capture->width;
    format.fmt.pix.height = capture->height;
    format.fmt.pix.pixelformat = V4L2_PIX_FMT_NV21;
    format.fmt.pix.field = V4L2_FIELD_ANY;
    struct v4l2_crop crop = {
        .type = V4L2_BUF_TYPE_VIDEO_OVERLAY,
        .c = { 0, 0, DISPLAY_WIDTH, DISPLAY_HEIGHT },
    };
    struct v4l2_requestbuffers request = {
        .count = BUFFER_COUNT,
        .type = V4L2_BUF_TYPE_VIDEO_CAPTURE,
        .memory = V4L2_MEMORY_MMAP,
    };
    if (ioctl(fd, VIDIOC_S_INPUT, &input) < 0 ||
        ioctl(fd, VIDIOC_S_PARM, &rate) < 0 ||
        ioctl(fd, VIDIOC_S_FMT, &format) < 0 ||
        format.fmt.pix.width != (unsigned)capture->width ||
        format.fmt.pix.height != (unsigned)capture->height ||
        format.fmt.pix.pixelformat != V4L2_PIX_FMT_NV21 ||
        ioctl(fd, VIDIOC_S_CROP, &crop) < 0 ||
        ioctl(fd, VIDIOC_REQBUFS, &request) < 0 ||
        request.count == 0 || request.count > BUFFER_COUNT) return -1;

    for (unsigned i = 0; i < request.count; ++i) {
        struct v4l2_buffer buffer = {
            .index = i,
            .type = V4L2_BUF_TYPE_VIDEO_CAPTURE,
            .memory = V4L2_MEMORY_MMAP,
        };
        if (ioctl(fd, VIDIOC_QUERYBUF, &buffer) < 0) return -1;
        void *pixels = mmap(NULL, buffer.length, PROT_READ | PROT_WRITE,
                            MAP_SHARED, fd, buffer.m.offset);
        if (pixels == MAP_FAILED) return -1;
        capture->buffers[i] = (struct mapped_buffer){ pixels, buffer.length };
        if (ioctl(fd, VIDIOC_QBUF, &buffer) < 0) return -1;
    }
    int type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
    if (ioctl(fd, VIDIOC_STREAMON, &type) < 0) return -1;
    capture->streaming = 1;
    return 0;
}

static uint8_t limit_byte(int value) {
    if (value < 0) return 0;
    if (value > 255) return 255;
    return (uint8_t)value;
}

static void nv21_to_rgba(const uint8_t *src, uint32_t *dst, int src_width, int src_height,
                         int width, int height) {
    const uint8_t *chroma = src + src_width * src_height;
    int columns[DISPLAY_WIDTH];
    uint32_t source_row[MAX_CAPTURE_WIDTH];
    int last_y = -1;
    for (int x = 0; x < width; ++x) columns[x] = x * src_width / width;
    for (int y = 0; y < height; ++y) {
        int source_y = y * src_height / height;
        uint32_t *row = dst + y * width;
        if (source_y == last_y) {
            memcpy(row, row - width, (size_t)width * sizeof(*row));
            continue;
        }
        last_y = source_y;
        const uint8_t *luma_row = src + source_y * src_width;
        const uint8_t *chroma_row = chroma + (source_y / 2) * src_width;
        for (int x = 0; x < src_width; ++x) {
            int luma = 298 * ((int)luma_row[x] - 16);
            int v = (int)chroma_row[x & ~1] - 128;
            int u = (int)chroma_row[(x & ~1) + 1] - 128;
            uint32_t red = limit_byte((luma + 409 * v + 128) >> 8);
            uint32_t green = limit_byte((luma - 100 * u - 208 * v + 128) >> 8);
            uint32_t blue = limit_byte((luma + 516 * u + 128) >> 8);
            source_row[x] = 0xff000000u | (blue << 16) | (green << 8) | red;
        }
        for (int x = 0; x < width; ++x) row[x] = source_row[columns[x]];
    }
}

JNIEXPORT jlong JNICALL
Java_com_carriez_flutter_1hbb_W2VideoCapture_openCapture(
    JNIEnv *env, jobject receiver, jint width, jint height, jint fps) {
    (void)env;
    (void)receiver;
    if ((width != 320 && width != 480 && width != 640) ||
        height != width * 9 / 16 || (fps != 5 && fps != 10)) return 0;
    struct capture *capture = calloc(1, sizeof(*capture));
    if (!capture) return 0;
    capture->width = width;
    capture->height = height;
    capture->fd = open("/dev/video12", O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (capture->fd < 0 || configure_capture(capture, fps) < 0) {
        close_capture(capture);
        return 0;
    }
    return (jlong)(intptr_t)capture;
}

JNIEXPORT jint JNICALL
Java_com_carriez_flutter_1hbb_W2VideoCapture_readFrame(
    JNIEnv *env, jobject receiver, jlong handle, jobject output, jint width, jint height) {
    (void)receiver;
    if (width <= 0 || width > DISPLAY_WIDTH || height <= 0 || height > DISPLAY_HEIGHT) return -1;
    uint32_t *pixels = (*env)->GetDirectBufferAddress(env, output);
    if (!pixels || (*env)->GetDirectBufferCapacity(env, output) != (jlong)width * height * 4) return -1;

    struct capture *capture = (struct capture *)(intptr_t)handle;
    struct v4l2_buffer buffer = {
        .type = V4L2_BUF_TYPE_VIDEO_CAPTURE,
        .memory = V4L2_MEMORY_MMAP,
    };
    if (ioctl(capture->fd, VIDIOC_DQBUF, &buffer) < 0) {
        return errno == EAGAIN || errno == EINTR ? 0 : -1;
    }

    const size_t frame_size = (size_t)capture->width * capture->height * 3 / 2;
    if (buffer.index >= BUFFER_COUNT ||
        capture->buffers[buffer.index].length < frame_size || buffer.bytesused != frame_size) return -1;
    nv21_to_rgba(capture->buffers[buffer.index].pixels, pixels,
                 capture->width, capture->height, width, height);
    return ioctl(capture->fd, VIDIOC_QBUF, &buffer) < 0 ? -1 : 1;
}

JNIEXPORT void JNICALL
Java_com_carriez_flutter_1hbb_W2VideoCapture_closeCapture(JNIEnv *env, jobject receiver, jlong handle) {
    (void)env;
    (void)receiver;
    close_capture((struct capture *)(intptr_t)handle);
}
