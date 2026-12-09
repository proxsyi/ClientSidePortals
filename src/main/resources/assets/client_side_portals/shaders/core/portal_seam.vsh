#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(std140) uniform Seam {
    mat4 Clip;
    vec4 Anim;
};
layout(location = 0) out vec2 stripUv;

void main() {
    gl_Position = Clip * vec4(Position, 1.0);
    stripUv = UV0;
}
