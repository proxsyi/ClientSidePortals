#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec3 Position;
layout(std140) uniform UnreadyView {
    mat4 ClipFromLocal;
};

void main() {
    gl_Position = ClipFromLocal * vec4(Position, 1.0);
}
