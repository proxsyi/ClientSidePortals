#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 0) out vec2 filmUv;
layout(std140) uniform ApertureView {
    mat4 ClipFromLocal;
    vec4 TargetSize;
    vec4 FilmRegion;
    vec4 FilmTiles;
    ivec4 ParentReference;
    ivec4 SourceReference;
};

void main() {
    filmUv = UV0;
    gl_Position = ClipFromLocal * vec4(Position, 1.0);
}
