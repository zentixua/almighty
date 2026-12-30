#version 150

uniform sampler2D Sampler0;

uniform float MaskLuminance;

in vec2 texCoord;
out vec4 fragColor;

void main() {

    vec4 tex = texture(Sampler0, texCoord);
    float maskValue = MaskLuminance > 0.5
            ? dot(tex.rgb, vec3(0.2126, 0.7152, 0.0722))
            : tex.a;
    fragColor = vec4(0.0, 0.0, 0.0, maskValue);
}
