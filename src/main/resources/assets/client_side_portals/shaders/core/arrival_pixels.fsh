#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

uniform sampler2D Sampler0;
layout(location = 0) in vec2 texCoord0;
layout(location = 1) in vec4 vertexColor;
layout(location = 0) out vec4 fragColor;

uint cellHash(uint n) {
    n = (n ^ (n >> 16u)) * 0x7feb352du;
    n = (n ^ (n >> 15u)) * 0x846ca68bu;
    return n ^ (n >> 16u);
}

void main() {
    // Fixed cells control only reveal order, not where terrain is sampled.
    // Each sample still comes from this frame at the current camera pose.
    uvec2 cell = uvec2(clamp(floor(texCoord0 * vec2(26.0, 15.0)), vec2(0.0), vec2(25.0, 14.0)));
    float phase = (1.0 - vertexColor.a);
    float delay = 0.44 * float(cellHash(1u + cell.x + 26u * cell.y) & 1023u) / 1023.0;
    float released = clamp((phase - delay) / 0.56, 0.0, 1.0);
    if (released >= 1.0) discard;

    vec4 snapshot = texture(Sampler0, texCoord0);
    float edge = 4.0 * released * (1.0 - released);
    snapshot.rgb = mix(snapshot.rgb, vec3(0.67, 0.46, 0.90), 0.09 * edge);
    snapshot.a *= (1.0 - released);
    fragColor = snapshot * ColorModulator;
}
