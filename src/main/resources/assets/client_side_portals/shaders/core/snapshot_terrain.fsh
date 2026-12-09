#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0;
layout(location = 0) in vec4 terrainColor;
layout(location = 1) in vec2 atlasUv;
layout(location = 2) in float exitDistance;
layout(location = 0) out vec4 fragColor;

void main() {
    if (exitDistance < 0.0) discard;
    vec4 texel = texture(Sampler0, atlasUv);
#ifdef PORTAL_TRANSLUCENT
    if (texel.a <= 0.01) discard;
    fragColor = vec4(texel.rgb * terrainColor.rgb, texel.a * terrainColor.a);
#else
    if (texel.a < 0.5) discard;
    fragColor = vec4(texel.rgb * terrainColor.rgb, 1.0);
#endif
}
