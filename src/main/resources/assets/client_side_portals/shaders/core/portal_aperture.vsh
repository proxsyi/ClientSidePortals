#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec3 Position;
layout(std140) uniform ApertureView {
    mat4 ClipFromLocal;
    vec4 TargetSize;
    mat4 PreviousClipFromLocal;
    vec4 PreviousWindow;
};

layout(location = 0) out vec4 currentClip;
layout(location = 1) out vec4 previousClip;

void main() {
    currentClip = ClipFromLocal * vec4(Position, 1.0);
    previousClip = PreviousClipFromLocal * vec4(Position, 1.0);
    gl_Position = currentClip;
}
