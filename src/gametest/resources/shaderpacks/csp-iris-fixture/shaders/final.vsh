#version 330 compatibility
out vec2 screenUv;
void main() {
    screenUv = gl_MultiTexCoord0.st;
    gl_Position = ftransform();
}
