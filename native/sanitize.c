/* Standalone sanitizer harness: intentionally no JVM or FFM to obscure native diagnostics. */
#include "src/glimt.h"
#include <dlfcn.h>
#include <errno.h>

typedef int (*decode_fn)(const uint8_t *, uint64_t, const glimt_limits *, glimt_image *);
typedef int (*encode_fn)(const glimt_image *, const glimt_encode_options *, glimt_image *);
typedef int (*resize_fn)(const glimt_image *, const glimt_resize_options *, glimt_image *);
typedef void (*release_fn)(void *);

static int sanitize_encode(void *library, release_fn release) {
    encode_fn encode = (encode_fn)dlsym(library, "glimt_encode");
    if (!encode) return 2;
    unsigned total = 0;
    for (uint32_t depth_index = 0; depth_index < 4; depth_index++) {
        const uint32_t depth = (uint32_t[]){8, 10, 12, 16}[depth_index];
        const uint32_t bytes_per_sample = depth > 8 ? 2 : 1;
        const uint32_t maximum = (1u << depth) - 1;
        for (uint32_t alpha = 0; alpha < 2; alpha++) {
            const uint32_t width = 1 + depth_index * 16, height = 1 + alpha * 22;
            const uint64_t stride = (uint64_t)width * 4 * bytes_per_sample + 8;
            const uint64_t size = stride * height;
            uint8_t *pixels = calloc(1, (size_t)size);
            if (!pixels) return 2;
            for (uint32_t y = 0; y < height; y++) for (uint32_t x = 0; x < width; x++) {
                if (depth > 8) {
                    uint16_t *sample = (uint16_t *)(pixels + y * stride) + x * 4;
                    sample[0] = (uint16_t)((x * 127u + y * 31u) & maximum);
                    sample[1] = (uint16_t)((x * 61u + y * 193u) & maximum);
                    sample[2] = (uint16_t)((x * 251u + y * 17u) & maximum);
                    sample[3] = (uint16_t)(alpha ? (x * 37u + y * 73u) & maximum : maximum);
                } else {
                    uint8_t *sample = pixels + y * stride + x * 4;
                    sample[0] = (uint8_t)(x * 127u + y * 31u);
                    sample[1] = (uint8_t)(x * 61u + y * 193u);
                    sample[2] = (uint8_t)(x * 251u + y * 17u);
                    sample[3] = alpha ? (uint8_t)(x * 37u + y * 73u) : UINT8_MAX;
                }
            }
            glimt_image input; glimt_init(&input);
            input.width = width; input.height = height; input.depth = depth; input.alpha = alpha;
            input.stride = stride; input.size = size; input.pixels = pixels;
            for (uint32_t progressive = 0; progressive < 2; progressive++) for (uint32_t chroma = 0; chroma < 2; chroma++) {
                glimt_encode_options options = {80, progressive ? 2 : 0, 1, 0, 0, chroma, 0, 0x123456, 16u << 20};
                glimt_image output;
                if (encode(&input, &options, &output)) abort();
                if (!output.pixels || output.size < 4 || output.size > options.max_output_bytes ||
                    output.pixels[0] != 0xff || output.pixels[1] != 0xd8 ||
                    output.pixels[output.size - 2] != 0xff || output.pixels[output.size - 1] != 0xd9) abort();
                release(output.pixels);
                total++;
            }
            free(pixels);
        }
    }
    uint8_t one_pixel[] = {1, 2, 3, 255};
    glimt_image input; glimt_init(&input);
    input.width = input.height = 1; input.stride = input.size = 4; input.pixels = one_pixel;
    glimt_encode_options limited = {80, 2, 1, 0, 0, 1, 0, 0xffffff, 16};
    glimt_image output;
    if (!encode(&input, &limited, &output) || output.pixels || output.icc) abort();
    input.size = 3;
    limited.max_output_bytes = 1u << 20;
    if (!encode(&input, &limited, &output) || output.pixels || output.icc) abort();
    printf("Sanitizer encode matrix: %u cases\n", total + 2);
    return 0;
}

static int sanitize_resize(void *library, release_fn release) {
    resize_fn resize = (resize_fn)dlsym(library, "glimt_resize");
    if (!resize) return 2;
    for (uint32_t depth_index = 0; depth_index < 2; depth_index++) {
        uint32_t depth = depth_index ? 16 : 8;
        for (uint32_t alpha = 0; alpha < 2; alpha++) {
            uint64_t stride = 127u * (depth_index ? 8u : 4u), size = stride * 97u;
            uint8_t *pixels = malloc((size_t)size);
            if (!pixels) return 2;
            for (uint64_t i = 0; i < size; i++) pixels[i] = (uint8_t)(i * 37u + i / 11u);
            if (!alpha) {
                if (depth_index) {
                    uint16_t *samples = (uint16_t *)pixels;
                    for (uint64_t i = 3; i < size / 2; i += 4) samples[i] = UINT16_MAX;
                } else {
                    for (uint64_t i = 3; i < size; i += 4) pixels[i] = UINT8_MAX;
                }
            }
            glimt_image input; glimt_init(&input);
            input.width = 127; input.height = 97; input.depth = depth; input.stride = stride;
            input.size = size; input.pixels = pixels; input.alpha = alpha;
            for (uint32_t filter = 0; filter < 4; filter++) for (uint32_t iteration = 1; iteration <= 12; iteration++) {
                glimt_resize_options options = {
                    1u + iteration * 17u % 251u, 1u + iteration * 29u % 191u, filter, 0, 32u << 20
                };
                glimt_image output;
                if (resize(&input, &options, &output)) abort();
                if (!output.pixels || output.width != options.width || output.height != options.height ||
                    output.size != output.stride * output.height || output.size > options.max_output_bytes) abort();
                release(output.pixels);
            }
            printf("Sanitizer resize depth %u, alpha %u: 48 cases\n", depth, alpha);
            fflush(stdout);
            free(pixels);
        }
    }
    puts("Sanitizer resize matrix: 192 cases");
    return 0;
}

static void sanitize_jpeg_regressions(decode_fn decode, release_fn release) {
    static const uint8_t lossless_1x64[102] = {
        0xff, 0xd8, 0xff, 0xee, 0x00, 0x0e, 0x41, 0x64, 0x6f, 0x62, 0x65, 0x00, 0x64, 0x00, 0x00, 0x00,
        0x00, 0x00, 0xff, 0xc3, 0x00, 0x11, 0x08, 0x00, 0x40, 0x00, 0x01, 0x03, 0x52, 0x11, 0x00, 0x47,
        0x11, 0x00, 0x42, 0x11, 0x00, 0xff, 0xc4, 0x00, 0x15, 0x00, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x07, 0xff, 0xda, 0x00, 0x0c,
        0x03, 0x52, 0x00, 0x47, 0x00, 0x42, 0x00, 0x01, 0x00, 0x00, 0x9f, 0xa8, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0xff, 0xd9
    };
    static const uint8_t lossless_16x16[174] = {
        0xff, 0xd8, 0xff, 0xee, 0x00, 0x0e, 0x41, 0x64, 0x6f, 0x62, 0x65, 0x00, 0x64, 0x00, 0x00, 0x00,
        0x00, 0x00, 0xff, 0xc3, 0x00, 0x11, 0x08, 0x00, 0x10, 0x00, 0x10, 0x03, 0x52, 0x11, 0x00, 0x47,
        0x11, 0x00, 0x42, 0x11, 0x00, 0xff, 0xc4, 0x00, 0x15, 0x00, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x07, 0xff, 0xda, 0x00, 0x0c,
        0x03, 0x52, 0x00, 0x47, 0x00, 0x42, 0x00, 0x01, 0x00, 0x00, 0x9f, 0xa8, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xff, 0xd9
    };
    glimt_limits limits = {1000000, 32u << 20, 1u << 20, 4096, 100, 1, 1, 1, 16};
    glimt_image out;
    if (decode(lossless_1x64, sizeof(lossless_1x64), &limits, &out) || out.width != 1 || out.height != 64 ||
        out.pixels[0] != 0x40 || out.pixels[1] != 0x80 || out.pixels[2] != 0xc0 || out.pixels[3] != 0xff) abort();
    release(out.pixels); release(out.icc);
    limits.target_width = 8; limits.target_height = 8;
    if (decode(lossless_16x16, sizeof(lossless_16x16), &limits, &out) || out.width != 16 || out.height != 16) abort();
    release(out.pixels); release(out.icc);
    limits.target_width = limits.target_height = 0;
    static const uint8_t tables_only[] = {0xff, 0xd8, 0xff, 0xd9};
    if (decode(tables_only, sizeof(tables_only), &limits, &out) != GLIMT_ERR_INVALID_INPUT || out.pixels || out.icc) abort();
    static const uint8_t bad_icc_marker[] = {
        0xff, 0xe2, 0x00, 0x0e, 'I', 'C', 'C', '_', 'P', 'R', 'O', 'F', 'I', 'L', 'E', 0x00
    };
    uint8_t bad_icc[sizeof(lossless_16x16) + sizeof(bad_icc_marker)];
    memcpy(bad_icc, lossless_16x16, 2);
    memcpy(bad_icc + 2, bad_icc_marker, sizeof(bad_icc_marker));
    memcpy(bad_icc + 2 + sizeof(bad_icc_marker), lossless_16x16 + 2, sizeof(lossless_16x16) - 2);
    if (decode(bad_icc, sizeof(bad_icc), &limits, &out) != GLIMT_ERR_INVALID_INPUT || out.pixels || out.icc) abort();
}

static void sanitize_png_regressions(decode_fn decode, int argc, char **argv) {
    int checked = 0;
    for (int arg = 2; arg < argc; arg++) {
        if (!strstr(argv[arg], "paris_icc_exif_xmp.png")) continue;
        FILE *file = fopen(argv[arg], "rb");
        if (!file || fseek(file, 0, SEEK_END)) abort();
        long length = ftell(file);
        if (length < 1) abort();
        rewind(file);
        uint8_t *data = malloc((size_t)length);
        if (!data || fread(data, 1, (size_t)length, file) != (size_t)length) abort();
        fclose(file);
        glimt_limits limits = {1000000, 32u << 20, 256, 4096, 100, 1, 1, 0, 0};
        glimt_image out;
        if (decode(data, (size_t)length, &limits, &out) != GLIMT_ERR_LIMITS || out.pixels || out.icc) abort();
        free(data);
        checked = 1;
    }
    if (!checked) abort();
}

static void sanitize_webp_regressions(decode_fn decode, release_fn release) {
    static const uint8_t webp_anim_subrect[90] = {
        0x52, 0x49, 0x46, 0x46, 0x52, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50, 0x56, 0x50, 0x38, 0x58,
        0x0a, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x01, 0x00, 0x00, 0x41, 0x4e,
        0x49, 0x4d, 0x06, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x41, 0x4e, 0x4d, 0x46,
        0x26, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x0a, 0x00, 0x00, 0x00, 0x56, 0x50, 0x38, 0x4c, 0x0d, 0x00, 0x00, 0x00, 0x2f, 0x00, 0x00, 0x00,
        0x00, 0xe8, 0x7f, 0x01, 0x0a, 0xd0, 0xff, 0x02, 0x00, 0x00
    };
    static const uint8_t webp_vp8x_vp8l_alpha[52] = {
        0x52, 0x49, 0x46, 0x46, 0x2c, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50, 0x56, 0x50, 0x38, 0x58,
        0x0a, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x56, 0x50,
        0x38, 0x4c, 0x0d, 0x00, 0x00, 0x00, 0x2f, 0x00, 0x00, 0x00, 0x10, 0x28, 0x45, 0x15, 0xea, 0x51,
        0xc0, 0x02, 0x00, 0x00
    };
    glimt_limits limits = {1000000, 32u << 20, 1u << 20, 4096, 100, 1, 1, 0, 0};
    glimt_image out;
    if (decode(webp_anim_subrect, sizeof(webp_anim_subrect), &limits, &out) ||
        out.width != 3 || out.height != 2 || !out.alpha || out.pixels[3] != 0 || out.pixels[11] != 255) abort();
    release(out.pixels); release(out.icc);
    if (decode(webp_vp8x_vp8l_alpha, sizeof(webp_vp8x_vp8l_alpha), &limits, &out) ||
        out.width != 1 || out.height != 1 || !out.alpha || out.pixels[3] != 128) abort();
    release(out.pixels); release(out.icc);
}

int main(int argc, char **argv) {
    if (argc < 3) return 2;
    uint8_t rgba8[] = {64,32,16,128, 9,9,9,0};
    uint16_t rgba16[] = {16384,8192,4096,32768, 9,9,9,0};
    glimt_image alpha; glimt_init(&alpha);
    alpha.width = 2; alpha.height = 1; alpha.stride = 8; alpha.pixels = rgba8;
    glimt_unpremultiply(&alpha);
    if (rgba8[0] != 128 || rgba8[1] != 64 || rgba8[2] != 32 || rgba8[3] != 128 || rgba8[4] != 0) abort();
    alpha.depth = 16; alpha.stride = 16; alpha.pixels = (uint8_t *)rgba16;
    glimt_unpremultiply(&alpha);
    if (rgba16[0] != 32768 || rgba16[1] != 16384 || rgba16[2] != 8192 || rgba16[3] != 32768 || rgba16[4] != 0) abort();
    void *library = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (!library) { fprintf(stderr, "%s\n", dlerror()); return 2; }
    decode_fn decode = (decode_fn)dlsym(library, "glimt_decode");
    release_fn release = (release_fn)dlsym(library, "glimt_release");
    if (!release) return 2;
    if (!decode) {
        if (dlsym(library, "glimt_encode")) return sanitize_encode(library, release);
        return sanitize_resize(library, release);
    }
    if (strstr(argv[1], "libglimt_jpeg.")) sanitize_jpeg_regressions(decode, release);
    if (strstr(argv[1], "libglimt_png.")) sanitize_png_regressions(decode, argc, argv);
    if (strstr(argv[1], "libglimt_webp.")) sanitize_webp_regressions(decode, release);
    glimt_limits limits = {1000000, 32u << 20, 1u << 20, 4096, 100, 1, 1, 0, 0};
    unsigned total = 0, valid = 0;
    for (int arg = 2; arg < argc; arg++) {
        FILE *file = fopen(argv[arg], "rb");
        if (!file) return 2;
        if (fseek(file, 0, SEEK_END)) return 2;
        long length = ftell(file);
        if (length < 1 || length > 2 * 1024 * 1024) { fclose(file); continue; }
        rewind(file);
        uint8_t *original = malloc((size_t)length), *input = malloc((size_t)length);
        if (!original || !input || fread(original, 1, (size_t)length, file) != (size_t)length) return 2;
        fclose(file);
        fprintf(stderr, "Sanitizing %s (129 cases)\n", argv[arg]);
        for (unsigned iteration = 0; iteration < 129; iteration++) {
            memcpy(input, original, (size_t)length);
            size_t size = (size_t)length;
            if (iteration > 0 && iteration < 65) size = (size_t)length * (iteration - 1) / 64;
            else if (iteration >= 65) input[((size_t)iteration * 104729) % (size_t)length] ^= (uint8_t)(iteration * 53);
            glimt_image result;
            int status = decode(input, size, &limits, &result);
            if (!status) {
                if (!result.pixels || !result.width || !result.height || result.size > limits.max_decoded_bytes) abort();
                if (!iteration) valid++;
                release(result.pixels); release(result.icc);
            } else if (result.pixels || result.icc) abort();
            total++;
        }
        free(original); free(input);
    }
    printf("Sanitizer corpus: %u inputs, %u valid originals\n", total, valid);
    return valid ? 0 : 1;
}
