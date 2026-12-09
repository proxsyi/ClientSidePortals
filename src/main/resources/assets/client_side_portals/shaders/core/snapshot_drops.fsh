#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D ItemAtlas;
layout(location = 0) in vec2 atlasUv;
layout(location = 1) in float exitDistance;
layout(location = 0) out vec4 fragColor;

void main() {
    if (exitDistance < 0) discard;
    vec4 texel = texture(ItemAtlas, atlasUv);
    if (texel.a < 0.5) discard;
    fragColor = vec4(texel.rgb, 1.0);
}
