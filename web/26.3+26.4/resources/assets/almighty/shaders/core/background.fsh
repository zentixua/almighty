#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0;
layout(std140) uniform BackgroundParams {
    vec4 BackgroundBox;
    vec4 BackgroundTile;
    vec4 BackgroundInfo;
    vec4 BackgroundAxis;
    vec4 BackgroundRadiiX;
    vec4 BackgroundRadiiY;
    vec4 BackgroundColor;
    vec4 BackgroundPositions0;
    vec4 BackgroundPositions1;
    vec4 BackgroundPositions2;
    vec4 BackgroundPositions3;
    vec4 BackgroundColor0;
    vec4 BackgroundColor1;
    vec4 BackgroundColor2;
    vec4 BackgroundColor3;
    vec4 BackgroundColor4;
    vec4 BackgroundColor5;
    vec4 BackgroundColor6;
    vec4 BackgroundColor7;
    vec4 BackgroundColor8;
    vec4 BackgroundColor9;
    vec4 BackgroundColor10;
    vec4 BackgroundColor11;
    vec4 BackgroundColor12;
    vec4 BackgroundColor13;
    vec4 BackgroundColor14;
    vec4 BackgroundColor15;
};

layout(location = 0) in vec2 backgroundCoord;
layout(location = 0) out vec4 fragColor;

float stopPosition(int index) {
    vec4 positions[4] = vec4[4](BackgroundPositions0, BackgroundPositions1,
            BackgroundPositions2, BackgroundPositions3);
    return positions[index / 4][index % 4];
}

bool outsideEllipse(vec2 edge, int corner) {
    vec2 radius = vec2(BackgroundRadiiX[corner], BackgroundRadiiY[corner]);
    if (radius.x <= 0.0 || radius.y <= 0.0) return false;
    if (edge.x >= radius.x || edge.y >= radius.y) return false;
    vec2 distance = (radius - edge) / radius;
    return dot(distance, distance) > 1.0;
}

bool outsideCorner(vec2 point) {
    vec2 opposite = BackgroundBox.xy - point;
    return outsideEllipse(point, 0)
            || outsideEllipse(vec2(opposite.x, point.y), 1)
            || outsideEllipse(opposite, 2)
            || outsideEllipse(vec2(point.x, opposite.y), 3);
}

void main() {
    vec2 point = backgroundCoord * BackgroundBox.xy;
    if (outsideCorner(point)) discard;
    int count = int(BackgroundInfo.x);
    if (count < 0) {
        vec4 color = texture(Sampler0, vec2(backgroundCoord.x, 1.0 - backgroundCoord.y));
        fragColor = color.a > 0.0 ? vec4(color.rgb / color.a, color.a) : vec4(0.0);
        return;
    }
    if (count == 0) {
        fragColor = BackgroundColor;
        return;
    }
    vec2 tilePoint = point - BackgroundTile.xy;
    if (BackgroundInfo.z > 0.5) tilePoint.x = mod(tilePoint.x, BackgroundTile.z);
    else if (tilePoint.x < 0.0 || tilePoint.x >= BackgroundTile.z) discard;
    if (BackgroundInfo.w > 0.5) tilePoint.y = mod(tilePoint.y, BackgroundTile.w);
    else if (tilePoint.y < 0.0 || tilePoint.y >= BackgroundTile.w) discard;
    float t = clamp(0.5 + dot(tilePoint - BackgroundTile.zw * 0.5, BackgroundAxis.xy)
            / BackgroundAxis.z, 0.0, 1.0);
    vec4 colors[16] = vec4[16](BackgroundColor0, BackgroundColor1, BackgroundColor2,
            BackgroundColor3, BackgroundColor4, BackgroundColor5, BackgroundColor6,
            BackgroundColor7, BackgroundColor8, BackgroundColor9, BackgroundColor10,
            BackgroundColor11, BackgroundColor12, BackgroundColor13, BackgroundColor14,
            BackgroundColor15);
    float first = stopPosition(0);
    float last = stopPosition(count - 1);
    if (BackgroundInfo.y > 0.5 && last - first > 0.0001) {
        t = first + mod(t - first, last - first);
    }
    vec4 color = colors[0];
    for (int i = 1; i < 16; i++) {
        if (i >= count) break;
        float next = stopPosition(i);
        if (t < next) {
            float previous = stopPosition(i - 1);
            color = mix(colors[i - 1], colors[i], clamp((t - previous) / max(next - previous, 0.000001), 0.0, 1.0));
            break;
        }
        color = colors[i];
    }
    fragColor = color;
}
