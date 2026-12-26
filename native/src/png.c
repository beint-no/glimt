#include "glimt.h"
#include <png.h>
#include <setjmp.h>
#include "color.h"
typedef struct { const uint8_t *data; size_t size, position; glimt_image *out; volatile int status; } png_input;
static void read_png(png_structp png, png_bytep target, png_size_t length) {
    png_input *input = (png_input *)png_get_io_ptr(png);
    if (length > input->size - input->position) png_error(png, "Truncated PNG");
    memcpy(target, input->data + input->position, length); input->position += length;
}
static void png_failure(png_structp png, png_const_charp message) {
    png_input *input = (png_input *)png_get_error_ptr(png);
    if (input->status == GLIMT_ERR_DIMENSIONS) {
        snprintf(input->out->error, sizeof(input->out->error), "Image dimensions exceed configured limits");
    } else {
        snprintf(input->out->error, sizeof(input->out->error), "%s", message);
    }
    png_longjmp(png, 1);
}
static void png_warning_handler(png_structp png, png_const_charp message) {
    png_input *input = (png_input *)png_get_error_ptr(png);
    if (!message) return;
    if (strstr(message, "exceeds user limit in IHDR")) {
        input->status = GLIMT_ERR_DIMENSIONS;
        return;
    }
    /* libpng reports an iCCP profile exceeding png_set_chunk_malloc_max as a
     * benign warning and drops the chunk. Fail explicitly so max_metadata_bytes
     * cannot silently strip a colour profile. */
    static const char suffix[] = "h: profile too long";
    const size_t length = strlen(message);
    if (!strncmp(message, "iCCP:", 5) && length >= sizeof(suffix) - 1 &&
        !strcmp(message + length - (sizeof(suffix) - 1), suffix)) {
        input->status = GLIMT_ERR_LIMITS;
        png_error(png, "Colour profile exceeds configured limit");
    }
}
API const char *glimt_version(void) { return PNG_LIBPNG_VER_STRING; }
API int glimt_decode(const uint8_t *data, uint64_t size, const glimt_limits *limits, glimt_image *out) {
    glimt_init(out);
    png_input input = {data, (size_t)size, 0, out, GLIMT_ERR_CODEC};
    png_structp png = png_create_read_struct(PNG_LIBPNG_VER_STRING, &input, png_failure, png_warning_handler);
    if (!png) return glimt_fail(out, "Cannot create PNG decoder");
    png_infop info = png_create_info_struct(png);
    if (!info) { png_destroy_read_struct(&png, NULL, NULL); return glimt_fail(out, "Cannot create PNG info"); }
    if (setjmp(png_jmpbuf(png))) {
        free(out->pixels); free(out->icc); out->pixels = out->icc = NULL;
        out->size = out->icc_size = 0;
        png_destroy_read_struct(&png, &info, NULL); return input.status;
    }
    png_set_read_fn(png, &input, read_png);
    png_set_user_limits(png, 65536, 65536);
    png_set_chunk_malloc_max(png, (png_alloc_size_t)limits->max_metadata_bytes);
    png_set_chunk_cache_max(png, 128);
    png_set_crc_action(png, PNG_CRC_ERROR_QUIT, PNG_CRC_ERROR_QUIT);
    png_read_info(png, info);
    out->width = png_get_image_width(png, info); out->height = png_get_image_height(png, info);
    int depth = png_get_bit_depth(png, info), color = png_get_color_type(png, info);
    out->depth = depth == 16 ? 16 : 8;
    int alloc_status = glimt_allocate(out, limits);
    if (alloc_status) { png_destroy_read_struct(&png, &info, NULL); return alloc_status; }
    if (color == PNG_COLOR_TYPE_PALETTE) png_set_palette_to_rgb(png);
    if (color == PNG_COLOR_TYPE_GRAY && depth < 8) png_set_expand_gray_1_2_4_to_8(png);
    const int transparency = png_get_valid(png, info, PNG_INFO_tRNS) != 0;
    out->alpha = (color & PNG_COLOR_MASK_ALPHA) || transparency;
    if (transparency) png_set_tRNS_to_alpha(png);
    if (color == PNG_COLOR_TYPE_GRAY || color == PNG_COLOR_TYPE_GRAY_ALPHA) png_set_gray_to_rgb(png);
    if (!(color & PNG_COLOR_MASK_ALPHA) && !transparency) png_set_add_alpha(png, depth == 16 ? 65535 : 255, PNG_FILLER_AFTER);
    if (depth == 16) png_set_swap(png);
    const int passes = png_set_interlace_handling(png);
    png_read_update_info(png, info);
    if (png_get_rowbytes(png, info) != out->stride) png_error(png, "Unexpected PNG row layout");
    /* Adam7 passes merge into retained rows; a single pass writes every byte. */
    if (passes > 1) memset(out->pixels, 0, (size_t)out->size);
    for (int pass = 0; pass < passes; pass++) for (uint32_t y = 0; y < out->height; y++)
        png_read_row(png, out->pixels + y * out->stride, NULL);
    png_read_end(png, NULL);
    png_charp name; int compression; png_bytep profile; png_uint_32 profile_size;
    int failed = 0;
    png_byte primaries, transfer, matrix, full_range;
    if (png_get_cICP(png, info, &primaries, &transfer, &matrix, &full_range)) {
        if (matrix != 0 || full_range != 1) failed = glimt_fail(out, "Narrow-range or matrix-coded PNG requires explicit range conversion");
        else { out->primaries = primaries; out->transfer = transfer; }
    } else if (png_get_iCCP(png, info, &name, &compression, &profile, &profile_size)) {
        failed = glimt_color(out, profile, profile_size, limits);
    } else if (!png_get_valid(png, info, PNG_INFO_sRGB)) {
        double gamma = 0.45455;
        const int has_gamma = png_get_gAMA(png, info, &gamma) != 0;
        cmsCIExyY white = {0.3127, 0.3290, 1.0};
        cmsCIExyYTRIPLE primaries = {{0.64, 0.33, 1.0}, {0.30, 0.60, 1.0}, {0.15, 0.06, 1.0}};
        const int has_chrm = png_get_cHRM(png, info, &white.x, &white.y,
            &primaries.Red.x, &primaries.Red.y, &primaries.Green.x, &primaries.Green.y,
            &primaries.Blue.x, &primaries.Blue.y) != 0;
        if (has_gamma || has_chrm) {
            cmsToneCurve *curve = gamma > 0 && gamma <= 10 ? cmsBuildGamma(NULL, 1.0 / gamma) : NULL;
            cmsToneCurve *curves[] = {curve, curve, curve};
            cmsHPROFILE generated = curve ? cmsCreateRGBProfile(&white, &primaries, curves) : NULL;
            cmsUInt32Number length = 0;
            if (!generated || !cmsSaveProfileToMem(generated, NULL, &length) || length > limits->max_metadata_bytes)
                failed = glimt_fail(out, "Invalid PNG gamma/chromaticities");
            else {
                /* Describe gamma and chromaticities as a profile, then let the
                 * shared colour path collapse the ones that render as sRGB. */
                void *described = malloc(length);
                if (!described || !cmsSaveProfileToMem(generated, described, &length))
                    failed = glimt_fail(out, "Cannot preserve PNG colour space");
                else failed = glimt_color(out, described, length, limits);
                free(described);
            }
            if (generated) cmsCloseProfile(generated);
            if (curve) cmsFreeToneCurve(curve);
        }
    }
    png_destroy_read_struct(&png, &info, NULL); return failed;
}
