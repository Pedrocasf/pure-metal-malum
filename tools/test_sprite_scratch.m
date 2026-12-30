// Animated sprites drawn through a small target and copied to the atlas give the atlas the same pixels as drawing them straight into it
// (SpriteScratch.java), and take less time where a driver splits the direct pass.
// clang -fobjc-arc -O1 -Wall -Werror -arch arm64 -mmacosx-version-min=14.0 -framework Metal -framework MetalFX
//   -framework QuartzCore -framework Foundation -framework AppKit -framework IOSurface tools/test_sprite_scratch.m -o /tmp/pm-sprites && /tmp/pm-sprites
#include "../src/main/native/puremetal.m"
#include <assert.h>
#include "test_submit.h"

#define SPRITES 90
#define RGBA8 6 // MetalConst.FORMAT_NAMES
#define W 4096
#define H 2048
#define SCRATCH 512

typedef struct { float dst[4], atlas[4]; } Sprite;

static void begin(PMDevice *d, void *target, int load, int w, int h) {
    float clear[4] = { 0.25f, 0.5f, 0.75f, 1.0f };
    assert(pm_pass_begin(d, 1, &target, &load, clear, NULL, 0, 0.0, w, h, 0, 0, w, h, "sprites"));
}

static void draw(PMDevice *d, void *pipeline, void *sampler, void **frames, const Sprite *s, int i) {
    pm_pass_set_pipeline(d, pipeline, NULL, 0, 0, 0.0f, 0.0f);
    pm_pass_set_bytes(d, s, sizeof(*s), 0);
    int kinds[4] = { 1, 2, 1, 2 }, indices[4] = { 0, 0, 1, 1 };
    void *objs[4] = { frames[i * 2], sampler, frames[i * 2 + 1], sampler };
    uint64_t offsets[4] = { 0 };
    pm_pass_bind(d, 4, kinds, indices, objs, offsets);
    pm_pass_draw(d, 0, 6, 1, 0, 0);
}

int main(void) {
    PMDevice *d = pm_device_create(0, 0);
    assert(d);
    uint64_t seqValue = 0, *seq = &seqValue;
    NSError *error = nil;
    // Like animate_sprite_interpolate: the quad reaches past the sprite by its padding, and two frames are mixed.
    id<MTLLibrary> lib = [DEV_MTL(d) newLibraryWithSource:
        @"#include <metal_stdlib>\nusing namespace metal;\n"
         "struct S { float4 dst; float4 atlas; }; struct V { float4 pos [[position]]; float2 uv; };\n"
         "vertex V v(uint i [[vertex_id]], constant S &s [[buffer(0)]]) {\n"
         "  float2 q[] = {{0,0},{1,0},{0,1},{0,1},{1,0},{1,1}}; V o;\n"
         "  o.pos = float4((s.dst.xy + q[i] * s.dst.zw) / s.atlas.xy * float2(2, -2) + float2(-1, 1), 0, 1);\n"
         "  o.uv = q[i] + s.atlas.zw * (q[i] * 2 - 1); return o; }\n"
         "fragment float4 f(V in [[stage_in]], texture2d<float> a [[texture(0)]], texture2d<float> b [[texture(1)]],\n"
         "  sampler sa [[sampler(0)]], sampler sb [[sampler(1)]]) {\n"
         "  return mix(a.sample(sa, in.uv, level(0)), b.sample(sb, in.uv, level(0)), 0.3); }\n" options:nil error:&error];
    assert(lib);
    MTLRenderPipelineDescriptor *pd = [MTLRenderPipelineDescriptor new];
    pd.vertexFunction = [lib newFunctionWithName:@"v"];
    pd.fragmentFunction = [lib newFunctionWithName:@"f"];
    pd.colorAttachments[0].pixelFormat = MTLPixelFormatRGBA8Unorm;
    id<MTLRenderPipelineState> state = [DEV_MTL(d) newRenderPipelineStateWithDescriptor:pd error:&error];
    assert(state);
    id<MTLSamplerState> sampler = [DEV_MTL(d) newSamplerStateWithDescriptor:[MTLSamplerDescriptor new]];
    void *pipeline = (__bridge void *)state, *samp = (__bridge void *)sampler;

    static void *frames[SPRITES * 2];
    static Sprite sprites[SPRITES];
    void *staging = pm_buffer_create(d, SPRITES * 2 * 4096);
    uint32_t *in = pm_buffer_contents(staging);
    for (int i = 0; i < SPRITES * 2 * 1024; i++) in[i] = (uint32_t)i * 2654435761u;
    for (int i = 0; i < SPRITES; i++) {
        int side = i % 9 == 0 ? 32 : 16, pad = i % 3 == 0 ? 1 : 0;
        for (int k = 0; k < 2; k++) {
            frames[i * 2 + k] = pm_texture_create(d, RGBA8, side, side, 1, 1, 5);
            pm_copy_buffer_to_texture(d, staging, (uint64_t)(i * 2 + k) * 4096, side * 4, side, frames[i * 2 + k], 0, 0, 0, 0, side, side);
        }
        int full = side + 2 * pad;
        sprites[i] = (Sprite){ { (float)((i * 811) % (W - 40)), (float)((i % 9) * 220 + (i / 9) * 20), (float)full, (float)full },
                               { W, H, (float)pad / (float)side, (float)pad / (float)side } };
    }
    // The last sprite touches the atlas's far corner.
    sprites[SPRITES - 1].dst[0] = W - sprites[SPRITES - 1].dst[2];
    sprites[SPRITES - 1].dst[1] = H - sprites[SPRITES - 1].dst[3];

    void *atlas[2], *scratch = pm_texture_create(d, RGBA8, SCRATCH, SCRATCH, 1, 1, 15);
    for (int k = 0; k < 2; k++) {
        atlas[k] = pm_texture_create(d, RGBA8, W, H, 1, 1, 15);
        begin(d, atlas[k], 1, W, H);
        pm_pass_end(d);
    }
    submit_and_wait(d, seq);
    double ms[2] = { 0 };
    for (int round = 0; round < 8; round++) {
        for (int k = 0; k < 2; k++) {
            uint64_t t = clock_gettime_nsec_np(CLOCK_UPTIME_RAW);
            begin(d, k ? scratch : atlas[0], k ? 2 : 0, k ? SCRATCH : W, k ? SCRATCH : H);
            int cells[SPRITES][2], x = 0, y = 0, row = 0;
            for (int i = 0; i < SPRITES; i++) {
                int w = (int)sprites[i].dst[2], h = (int)sprites[i].dst[3];
                if (k) {
                    if (x + w > SCRATCH) { x = 0; y += row; row = 0; }
                    cells[i][0] = x; cells[i][1] = y;
                    pm_pass_set_viewport(d, x - (int)sprites[i].dst[0], y - (int)sprites[i].dst[1], W, H);
                    pm_pass_set_scissor(d, x, y, w, h);
                    x += w;
                    if (h > row) row = h;
                }
                draw(d, pipeline, samp, frames, &sprites[i], i);
            }
            pm_pass_end(d);
            if (k) for (int i = 0; i < SPRITES; i++)
                pm_copy_texture_to_texture(d, scratch, atlas[1], 0, cells[i][0], cells[i][1], (int)sprites[i].dst[0], (int)sprites[i].dst[1],
                                           (int)sprites[i].dst[2], (int)sprites[i].dst[3]);
            submit_and_wait(d, seq);
            if (round) ms[k] += (double)(clock_gettime_nsec_np(CLOCK_UPTIME_RAW) - t) / 7e6;
        }
    }
    void *back[2];
    for (int k = 0; k < 2; k++) {
        back[k] = pm_buffer_create(d, W * H * 4);
        pm_copy_texture_to_buffer(d, atlas[k], 0, 0, 0, 0, W, H, back[k], 0, W * 4);
    }
    submit_and_wait(d, seq);
    const uint32_t *a = pm_buffer_contents(back[0]), *b = pm_buffer_contents(back[1]);
    int wrong = 0, drawn = 0;
    for (int i = 0; i < W * H; i++) { wrong += a[i] != b[i]; drawn += a[i] != a[W * 200 - 1]; }
    printf("direct %.2f ms, through the scratch %.2f ms; %d pixels drawn, %d differ\n", ms[0], ms[1], drawn, wrong);
    assert(drawn > SPRITES * 200 && wrong == 0);
    puts("PASS sprites drawn through the scratch match sprites drawn into the atlas");
    return 0;
}
