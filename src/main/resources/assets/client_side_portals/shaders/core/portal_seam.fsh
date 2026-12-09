#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform Seam {
    mat4 Clip;
    vec4 Anim;
};
layout(location = 0) in vec2 stripUv;
layout(location = 0) out vec4 fragColor;

void main() {
    float grain = fract(sin(dot(floor(stripUv * vec2(11.0, 4.0)) + floor(Anim.x * 7.0),
                               vec2(12.9898, 78.233))) * 43758.5453);
    float dust = smoothstep(0.57, 0.94, grain);
    float blend = (1.0 - smoothstep(0.16, 1.0, stripUv.y)) * Anim.y;
    vec3 hue = mix(vec3(0.64, 0.22, 0.96), vec3(0.93, 0.68, 1.0), dust * 0.7);
    fragColor = vec4(hue, blend * (0.20 + dust * 0.52) * mix(1.0, 0.82, Anim.z));
}
