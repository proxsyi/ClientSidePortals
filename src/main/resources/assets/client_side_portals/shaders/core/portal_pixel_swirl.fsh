#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D VanillaPortal;
layout(location = 0) in vec2 portalUv;
layout(location = 1) in float opacity;
layout(location = 0) out vec4 fragColor;

void main() {
    vec4 animatedPortal = texture(VanillaPortal, portalUv);
    if (animatedPortal.a < 0.02) discard;
    fragColor = vec4(animatedPortal.rgb, animatedPortal.a * opacity);
}
