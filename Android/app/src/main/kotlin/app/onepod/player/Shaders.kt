package app.onepod.player

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi

// Ported from iOS/1Pod/Shaders.metal, as AGSL for RuntimeShader (Android 13, API 33, and up).
// Composables hold a shader as `Any?` and only functions marked @RequiresApi(TIRAMISU) cast it to
// RuntimeShader. 1.0.1's release build, once R8 had moved code about, failed on Android 10 with
// "Failed resolution of: Landroid/graphics/RuntimeShader" where LCDGlass kept a RuntimeShader?.
//
// The maths and constants are the Metal ones. What differs:
// - Metal's functions get their position in points. AGSL gets pixels, so each shader divides by
//   `density` (pixels per dp) first, and every length handed in is in dp. The constants that are
//   lengths, such as the 7-point shadow under the bezel, therefore mean the same size on both.
// - SwiftUI hands a colorEffect the pixel's color and a layerEffect a layer to sample. Here a
//   colorEffect samples its picture through the child shader `image`, and a layerEffect samples
//   `layer`, which RenderEffect.createRuntimeShaderEffect binds to what the view drew.
// - Metal's smoothstep is called with its edges reversed in two places. GLSL leaves that undefined,
//   so the formula is written out (`ramp`), which is what Metal computes.
// - `saturate` is written as clamp(…, 0, 1).
// Below API 33 there are no runtime shaders, and Materials.kt draws plain stand-ins.

/** The device's material passes. */
object Shaders {
    /** Runtime shaders exist from Android 13. Below that the plain fallbacks in Materials.kt draw. */
    @get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    val available: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !plain

    /** A debug build can turn the shaders off to look at the fallbacks. */
    @Volatile var plain = false

    private const val common = """
        float hash21(float2 p) {
            p = fract(p * float2(123.34, 456.21));
            p += dot(p, p + 45.32);
            return fract(p.x * p.y);
        }

        float sdRoundRect(float2 p, float2 halfSize, float r) {
            float2 q = abs(p) - halfSize + r;
            return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
        }

        float2 roundRectNormal(float2 p, float2 halfSize, float r) {
            float2 e = float2(1.0, 0.0);
            float dx = sdRoundRect(p + e.xy, halfSize, r) - sdRoundRect(p - e.xy, halfSize, r);
            float dy = sdRoundRect(p + e.yx, halfSize, r) - sdRoundRect(p - e.yx, halfSize, r);
            return normalize(float2(dx, dy) + 1e-5);
        }

        float gauss(float x, float width) {
            float t = x / width;
            return exp(-t * t);
        }

        // smoothstep as Metal computes it, also with the edges the other way round.
        float ramp(float edge0, float edge1, float x) {
            float t = clamp((x - edge0) / (edge1 - edge0), 0.0, 1.0);
            return t * t * (3.0 - 2.0 * t);
        }
    """

    /** The transmissive LCD: pixel grid, subpixels, backlight, viewing angle. */
    const val lcdPanel = common + """
        uniform shader layer;
        uniform float2 size;
        uniform float pitch;
        uniform float2 tilt;
        uniform float power;
        uniform float density;

        half4 main(float2 fragCoord) {
            float2 position = fragCoord / density;
            half4 source = layer.eval(fragCoord);
            float alpha = float(source.a);
            if (alpha <= 0.0) { return source; }
            float3 rgb = float3(source.rgb) / alpha;
            float2 uv = position / size;

            // Liquid crystal never closes fully, and the panel sits a touch cool.
            rgb = mix(float3(0.045, 0.052, 0.058), rgb, 0.955);
            rgb *= float3(0.985, 1.0, 1.012);

            // A TN panel shifts gamma with the vertical viewing angle.
            float angle = (uv.y - 0.5) * 0.10 + tilt.y * 0.16 + (uv.y - 0.5) * tilt.y * 0.22;
            rgb = pow(max(rgb, 0.0), float3(1.0 + angle));

            // Edge-lit backlight: brightest low and central, falling off into the corners.
            float2 c = (uv - float2(0.5, 0.56)) * float2(1.0, 1.12);
            float falloff = 1.0 - 0.17 * pow(length(c) * 1.42, 2.4);
            float bleed = 0.035 * ramp(0.86, 1.0, uv.y) * (0.6 + 0.4 * sin(uv.x * 37.0));
            float light = (falloff + bleed) * (1.0 + tilt.x * (uv.x - 0.5) * 0.10);

            // Pixel aperture and the RGB stripe inside each pixel.
            float2 cell = fract(position / pitch);
            float aperture = ramp(0.0, 0.2, cell.x) * ramp(1.0, 0.8, cell.x)
                * ramp(0.0, 0.2, cell.y) * ramp(1.0, 0.8, cell.y);
            float3 stripe = float3(
                gauss(cell.x - 0.24, 0.26),
                gauss(cell.x - 0.50, 0.26),
                gauss(cell.x - 0.76, 0.26)
            );
            stripe = mix(float3(1.0), 0.86 + stripe * 0.34, 0.5);
            rgb *= mix(0.80, 1.0, aperture) * stripe * 1.09;

            float lit = mix(0.16, 1.0, power);
            rgb = rgb * light * lit + float3(0.010, 0.012, 0.014) * (1.0 - power);
            return half4(half3(clamp(rgb, 0.0, 1.0) * alpha), half(alpha));
        }
    """

    /** The molded housing: refraction and thicker tint toward the edge. */
    const val shellPlastic = common + """
        uniform shader image;
        uniform float4 shell;
        uniform float2 tilt;
        uniform float density;

        half4 main(float2 fragCoord) {
            float2 position = fragCoord / density;
            half4 color = image.eval(fragCoord);
            float alpha = float(color.a);
            if (alpha <= 0.0) { return color; }
            float3 rgb = float3(color.rgb) / alpha;

            // How much of this pixel is dyed plastic, as opposed to board, metal or glass.
            float dye = clamp((min(rgb.r, rgb.b) - rgb.g) * 3.4, 0.0, 1.0);

            // Clear plastic carries light sideways: it brightens a little on the side tipped toward
            // the light. Kept slight. Any more and the dye glows around the edge like a halo.
            float2 uv = (position - shell.xy) / shell.zw - 0.5;
            float lean = dot(uv, tilt) * 1.6;
            rgb *= 1.0 + dye * (0.03 + 0.10 * lean);

            float grain = (hash21(floor(position * 2.0)) - 0.5) * 0.010 * dye;
            return half4(half3(clamp(rgb + grain, 0.0, 1.0) * alpha), half(alpha));
        }
    """

    /**
     * The metal player is a photograph of a silver one. This pass evens out the studio light it was
     * shot under, dyes the aluminum for the other anodized colors, turns the pale wheel dark for
     * the black player, and lets the satin surface answer the light.
     */
    const val classicFinish = common + """
        uniform shader image;
        uniform float4 shell;
        uniform float4 window;
        uniform float windowRadius;
        uniform float3 wheel;
        uniform float capRadius;
        uniform float3 dye;
        uniform float dark;
        uniform float2 tilt;
        uniform float density;

        half4 main(float2 fragCoord) {
            float2 position = fragCoord / density;
            half4 color = image.eval(fragCoord);
            float alpha = float(color.a);
            if (alpha <= 0.0) { return color; }
            // The black glass stays as it was photographed. Its corners are rounded, and the
            // aluminum that fills them has to be regraded with the rest of the face.
            float2 windowHalf = window.zw * 0.5;
            float onGlass = 1.0 - ramp(-0.6, 0.6, sdRoundRect(position - (window.xy + windowHalf), windowHalf, windowRadius));
            if (onGlass >= 1.0) { return color; }
            float3 original = float3(color.rgb) / alpha;
            float3 rgb = original;
            float2 uv = (position - shell.xy) / shell.zw;

            // The lamp sat to the left, so the right side came out darker. Lift it most of the way back,
            // and take out the faint cast the backdrop left in the metal.
            rgb *= 1.0 + 0.50 * clamp(uv.x - 0.12, 0.0, 1.0) + 0.06 * clamp(uv.y - 0.5, 0.0, 1.0);
            rgb = mix(float3(dot(rgb, float3(0.299, 0.587, 0.114))), rgb, 0.35);

            float r = length(position - wheel.xy);
            float onWheel = 1.0 - ramp(wheel.z - 1.0, wheel.z + 0.6, r);
            float onCap = 1.0 - ramp(capRadius - 1.0, capRadius + 0.6, r);
            float ring = onWheel * (1.0 - onCap);

            // Aluminum: the face and the center button take the dye. The pool of light slides with the tilt.
            float2 toPool = (uv - (float2(0.32, 0.24) + tilt * float2(0.42, 0.32))) * float2(1.0, shell.w / shell.z);
            float pool = exp(-dot(toPool, toPool) * 2.2);
            float2 cell = floor(position * 3.0);
            float wink = 0.5 + 0.5 * sin(hash21(cell + 3.0) * 6.2832 + tilt.x * 12.0 + tilt.y * 9.0);
            float fleck = ramp(0.972, 1.0, hash21(cell + 7.0)) * wink;
            float3 aluminum = rgb * dye * (0.93 + 0.17 * pool) + fleck * (0.05 + 0.10 * pool) * (0.4 + dye * 0.6);

            // Wheel: pale plastic as photographed, or its negative for the black player, which
            // also turns the grey legends white.
            float level = dot(rgb, float3(0.299, 0.587, 0.114));
            float3 paleWheel = rgb * (0.97 + 0.06 * pool);
            float3 darkWheel = float3(clamp(2.36 - 3.02 * level, 0.0, 1.0) * 0.92 + 0.035);
            float3 plastic = mix(paleWheel, darkWheel, dark);

            float3 result = mix(mix(aluminum, plastic, ring), original, onGlass);
            return half4(half3(clamp(result, 0.0, 1.0) * alpha), half(alpha));
        }
    """

    /** One light for the whole face: bevels, gloss, glass glare, wheel sheen. */
    const val deviceLight = common + """
        uniform float4 shell;
        uniform float radius;
        uniform float4 lcd;
        uniform float3 wheel;
        uniform float capRadius;
        uniform float2 tilt;
        uniform float3 press;
        uniform float shine;
        uniform float relief;
        uniform float density;

        float4 over(float4 under, float3 color, float alpha) {
            alpha = clamp(alpha, 0.0, 1.0);
            return float4(under.rgb * (1.0 - alpha) + color * alpha, under.a * (1.0 - alpha) + alpha);
        }

        half4 main(float2 fragCoord) {
            float2 position = fragCoord / density;
            // `shine` is how mirror-like the housing is: 1 for clear plastic, low for satin metal.
            // `relief` is how far the wheel and cap stand off the face: 1 when raised, 0 when flush.
            float4 acc = float4(0.0);
            float3 white = float3(1.0, 0.99, 0.97);
            float3 black = float3(0.02, 0.0, 0.04);
            float2 toLight = normalize(float2(-0.46, -0.89) + tilt * 0.9);

            float2 halfSize = shell.zw * 0.5;
            float2 p = position - (shell.xy + halfSize);
            float inside = -sdRoundRect(p, halfSize, radius);
            // Nothing is lit outside the housing. The rest of the panel stays off.
            if (inside <= -0.5) { return half4(0.0); }
            float onDevice = ramp(-0.5, 0.5, inside);
            float2 n = roundRectNormal(p, halfSize, radius);
            float facing = dot(n, toLight);

            float2 lcdMin = lcd.xy;
            float2 lcdMax = lcd.xy + lcd.zw;
            float2 lcdEdge = min(position - lcdMin, lcdMax - position);
            float lcdInside = min(lcdEdge.x, lcdEdge.y);
            float onLCD = ramp(-0.5, 0.5, lcdInside);

            float2 q = position - wheel.xy;
            float r = length(q);
            float2 qn = q / max(r, 1e-4);
            float onWheel = 1.0 - ramp(wheel.z - 0.75, wheel.z + 0.75, r);
            float onCap = 1.0 - ramp(capRadius - 0.75, capRadius + 0.75, r);
            float onShell = (1.0 - onLCD) * (1.0 - onWheel);

            // Housing: a glint that rides the molded edge toward the light, and a broad gloss band.
            float edge = 1.0 - ramp(0.0, 2.2, inside);
            acc = over(acc, white, edge * 0.16 * pow(max(facing, 0.0), 2.0));
            acc = over(acc, black, edge * 0.10 * max(-facing, 0.0));

            float2 along = normalize(float2(0.78, 0.62));
            float t = dot(position - shell.xy, along) / shell.w;
            float center = 0.52 + tilt.x * 0.36 + tilt.y * 0.24;
            float gloss = gauss(t - center, 0.085) * 0.10 + gauss(t - center - 0.19, 0.022) * 0.065
                + gauss(t - center + 0.34, 0.05) * 0.035;
            acc = over(acc, white, gloss * shine * onShell);
            float sparkle = step(0.9975, hash21(floor(position * 1.5))) * gauss(t - center, 0.16);
            acc = over(acc, white, sparkle * 0.45 * onShell * shine);

            // LCD cover glass: shadow thrown by the bezel, then a soft reflection.
            float2 lcdUV = (position - lcdMin) / lcd.zw;
            float bezelShadow = (1.0 - ramp(0.0, 7.0, position.y - lcdMin.y)) * 0.42
                + (1.0 - ramp(0.0, 5.0, position.x - lcdMin.x)) * 0.26
                + (1.0 - ramp(0.0, 3.0, lcdMax.x - position.x)) * 0.12
                + (1.0 - ramp(0.0, 3.0, lcdMax.y - position.y)) * 0.10;
            acc = over(acc, black, bezelShadow * onLCD);
            float glare = gauss(t - center + 0.05, 0.11) * 0.075 + gauss(t - center - 0.15, 0.02) * 0.045;
            glare += pow(1.0 - clamp(lcdUV.y, 0.0, 1.0), 3.0) * 0.035;
            acc = over(acc, white, glare * onLCD);

            // Wheel: matte, so the light smears into two soft lobes instead of a spot.
            float ring = onWheel * (1.0 - onCap);
            float lobe = pow(max(dot(qn, toLight), 0.0), 5.0);
            float back = pow(max(dot(qn, -toLight), 0.0), 9.0);
            float radial = ramp(capRadius, wheel.z, r);
            acc = over(acc, white, ring * (lobe * 0.085 + back * 0.03) * (0.55 + 0.45 * radial));
            float tooth = (hash21(floor(position * 3.0)) - 0.5);
            acc = over(acc, tooth > 0.0 ? white : black, ring * abs(tooth) * 0.055);
            float lipWheel = gauss(r - wheel.z + 1.6, 1.3) * onWheel;
            acc = over(acc, white, lipWheel * 0.30 * max(dot(qn, toLight), 0.0) * relief);
            acc = over(acc, black, lipWheel * 0.45 * max(dot(qn, -toLight), 0.0) * relief);
            float gapShadow = gauss(r - wheel.z - 1.5, 2.2) * (1.0 - onWheel);
            acc = over(acc, black, gapShadow * (0.30 + 0.25 * max(dot(qn, -toLight), 0.0)) * relief);

            // Where a finger is pressing, the surface dips out of the light.
            float2 pressAt = wheel.xy + press.xy;
            float dip = gauss(length(position - pressAt), wheel.z * 0.34) * press.z;
            acc = over(acc, black, dip * 0.30 * onWheel);

            // Center cap: a clear dome with a hot spot and a rim that catches light.
            float2 spotAt = wheel.xy + toLight * capRadius * 0.46;
            float spot = gauss(length(position - spotAt), capRadius * 0.20);
            acc = over(acc, white, spot * 0.42 * onCap * relief);
            float capRim = gauss(r - capRadius + 2.2, 1.6) * onCap;
            acc = over(acc, white, capRim * (0.10 + 0.5 * max(dot(qn, toLight), 0.0)) * relief);
            float caustic = gauss(r - capRadius * 0.80, capRadius * 0.09) * max(dot(qn, -toLight), 0.0);
            acc = over(acc, white, caustic * 0.20 * onCap * relief);

            acc *= onDevice;
            return half4(acc);
        }
    """

    /** A camera frame reduced to what a small sensor and a small panel would show. */
    const val sensorRaw = common + """
        uniform shader layer;
        uniform float2 size;
        uniform float cells;
        uniform float seed;
        uniform float density;

        half4 main(float2 fragCoord) {
            float2 position = fragCoord / density;
            float cellSize = size.x / cells;
            float2 snapped = (floor(position / cellSize) + 0.5) * cellSize;
            half4 source = layer.eval(snapped * density);
            float3 rgb = float3(source.rgb);
            float noise = hash21(floor(position / cellSize) + seed) - 0.5;
            rgb += noise * 0.06;
            rgb = floor(clamp(rgb, 0.0, 1.0) * 24.0 + 0.5) / 24.0;
            float2 uv = position / size - 0.5;
            rgb *= 1.0 - dot(uv, uv) * 0.55;
            return half4(half3(rgb), source.a);
        }
    """

    /** A layer effect: the view's own drawing is bound to the shader's `layer`. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun layerEffect(shader: RuntimeShader): RenderEffect = RenderEffect.createRuntimeShaderEffect(shader, "layer")

    /** A color effect over a picture: the picture is bound to the shader's `image`. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun colorEffect(shader: RuntimeShader, image: Shader): RuntimeShader = shader.apply { setInputShader("image", image) }
}
