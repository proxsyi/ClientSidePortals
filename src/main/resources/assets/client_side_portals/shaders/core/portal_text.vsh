#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;
layout(location = 3) in ivec2 UV2;

layout(std140) uniform TextView {
    mat4 Clip;
    vec4 HiddenPlane;
};
uniform sampler2D TextLightmap;

layout(location = 0) out vec2 glyphUv;
layout(location = 1) out float exitDistance;
layout(location = 2) out vec4 vertexColor;

void main() {
    vec4 point = vec4(Position, 1.0);
    gl_Position = Clip * point;
    glyphUv = UV0;
    exitDistance = dot(HiddenPlane, point);
    vertexColor = vec4(Color.rgb * texelFetch(TextLightmap, clamp(UV2, ivec2(0), ivec2(15)), 0).rgb, Color.a);
}
