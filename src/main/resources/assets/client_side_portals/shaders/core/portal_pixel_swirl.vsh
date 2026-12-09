#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec3 Position;
layout(std140) uniform Swirl {
    mat4 Clip;
    vec4 Origin;
    vec4 Grid;
    vec4 Atlas;
    vec4 Effect;
};
layout(location = 0) out vec2 portalUv;
layout(location = 1) out float opacity;

void main() {
    int id = gl_InstanceIndex;
    int rowSize = int(Grid.z);
    vec2 cell = vec2(float(id % rowSize), float(id / rowSize));
    vec2 uv = (cell + 0.5) / Grid.zw;
    vec2 centered = uv - 0.5;
    float radius = length(centered);
    float lift = sin(Effect.x * 1.8 - radius * 7.0) * 0.5 + 0.5;
    float angle = 0.075 * sin(Effect.x * 1.6 - radius * 7.0) * (1.0 - smoothstep(0.15, 0.72, radius));
    mat2 twist = mat2(cos(angle), sin(angle), -sin(angle), cos(angle));
    vec2 size = Grid.xy / Grid.zw;
    vec2 plane = (twist * centered + 0.5) * Grid.xy + (Position.xy - 0.5) * size * 0.68;
    float depth = Effect.y * (0.075 - lift * 0.035 * (1.0 - radius) + (Position.z - 0.5) * 0.06);
    vec3 point = Origin.w > 0.5 ? vec3(plane.x, plane.y, depth) : vec3(depth, plane.y, plane.x);
    gl_Position = Clip * vec4(Origin.xyz + point, 1.0);
    portalUv = mix(Atlas.xy, Atlas.zw, uv);
    opacity = (0.23 + 0.12 * lift) * (1.0 - Effect.z);
}
