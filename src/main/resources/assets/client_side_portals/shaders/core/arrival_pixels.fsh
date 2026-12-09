#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

layout(location = 0) in vec2 texCoord0;
layout(location = 1) in vec4 vertexColor;
layout(location = 0) out vec4 fragColor;

uint cellHash(uint n) {
    n = (n ^ (n >> 16u)) * 0x7feb352du;
    n = (n ^ (n >> 15u)) * 0x846ca68bu;
    return n ^ (n >> 16u);
}

void main() {
    // Let the purple film pull outwards from the center while the tile gaps
    // widen. It never covers the destination with opaque or frozen pixels.
    float phase = 1.0 - vertexColor.a;
    vec2 uv = (texCoord0 - 0.5) / (1.0 + 0.45 * phase) + 0.5;
    vec2 grid = uv * vec2(26.0, 15.0);
    uvec2 cell = uvec2(clamp(floor(grid), vec2(0.0), vec2(25.0, 14.0)));
    uint hash = cellHash(1u + cell.x + 26u * cell.y);
    float delay = 0.35 * float(hash & 1023u) / 1023.0;
    float released = clamp((phase - delay) / 0.65, 0.0, 1.0);
    float halfSize = 0.5 * (1.0 - released);
    vec2 offset = abs(fract(grid) - 0.5);
    if (released >= 1.0 || max(offset.x, offset.y) > halfSize) discard;

    float shade = float((hash >> 10u) & 31u) / 31.0;
    vec3 violet = mix(vec3(0.41, 0.18, 0.62), vec3(0.67, 0.46, 0.90), shade);
    fragColor = vec4(violet, min(0.12, 0.14 * (1.0 - phase)) * (1.0 - released)) * ColorModulator;
}
