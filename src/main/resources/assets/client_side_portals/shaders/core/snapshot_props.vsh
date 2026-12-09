#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;
layout(std140) uniform PropView {
    mat4 Clip;
    vec4 HiddenPlane;
};
layout(location = 0) out vec2 atlasUv;
layout(location = 1) out float exitDistance;
layout(location = 2) out vec4 vertexColor;

void main() {
    vec4 point = vec4(Position, 1.0);
    gl_Position = Clip * point;
    atlasUv = UV0;
    exitDistance = dot(HiddenPlane, point);
    vertexColor = Color;
}
