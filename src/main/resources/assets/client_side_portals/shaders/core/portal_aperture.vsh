#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec3 Position;
layout(std140) uniform ApertureView {
    mat4 ClipFromLocal;
    vec4 TargetSize;
};

void main() {
    gl_Position = ClipFromLocal * vec4(Position, 1.0);
}
