#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D BoatTexture;
layout(location = 0) in vec2 textureUv;
layout(location = 1) in float exitDistance;
layout(location = 2) in vec3 vertexLight;
layout(location = 0) out vec4 fragColor;

void main() {
    if (exitDistance < 0.0) discard;
    vec4 texel = texture(BoatTexture, textureUv);
    if (texel.a < 0.5) discard;
    fragColor = vec4(texel.rgb * vertexLight, 1.0);
}
