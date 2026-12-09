#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D GlyphTexture;
layout(location = 0) in vec2 glyphUv;
layout(location = 1) in float exitDistance;
layout(location = 2) in vec4 vertexColor;
layout(location = 0) out vec4 fragColor;
void main() {
    if (exitDistance < 0.0) discard;
    vec4 texel = texture(GlyphTexture, glyphUv);
#ifdef MONOCHROME
    texel = texel.rrrr;
#endif
    vec4 color = texel * vertexColor;
    if (color.a <= 0.004) discard;
    fragColor = color;
}
