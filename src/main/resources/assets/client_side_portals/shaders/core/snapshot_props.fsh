#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D PropTexture;
layout(location = 0) in vec2 atlasUv;
layout(location = 1) in float exitDistance;
layout(location = 2) in vec4 vertexColor;
layout(location = 0) out vec4 fragColor;

void main() {
    if (exitDistance < 0.0) discard;
    vec4 fragment = texture(PropTexture, atlasUv) * vertexColor;
    if (fragment.a < 0.5) discard;
    fragColor = vec4(fragment.rgb, 1.0);
}
