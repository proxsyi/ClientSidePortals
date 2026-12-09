#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D PortalColor;
layout(std140) uniform ApertureView {
    mat4 ClipFromLocal;
    vec4 TargetSize;
};
layout(location = 0) out vec4 fragColor;

void main() {
    vec2 uv = gl_FragCoord.xy / TargetSize.xy;
    fragColor = texture(PortalColor, uv);
}
