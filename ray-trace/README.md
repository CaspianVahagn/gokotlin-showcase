# ray-trace

A small path tracer written in Kotlin® for gokt, a compiler that turns Kotlin® source code into Go. It has no window: one run writes three PNG files. It uses the Go standard library and the gokt runtime module, nothing else. It tries to show `infix` functions, operators and floating point math, so that the formulas in the code read as on paper. It has no original program to compare with.

`mirror.png`: every object is a perfect mirror.

![Mirrors](pictures/mirror.png)

`roughness-1.png`: cube 0.1, sphere 0.35, pyramid 0.6.

![Different roughness](pictures/roughness-1.png)

`roughness-2.png`: the same metals, cube 0.6, sphere 0.1, pyramid 0.35. Only the roughness has changed.

![The same, assigned differently](pictures/roughness-2.png)

## Run and test

Needs Go 1.27, JDK 25 and the compiler `gokt`.

```bash
gokt run                                              # three pictures of 1280 x 720 in pictures/, 256 paths per pixel
gokt run -- --width 480 --grid 4 --out /tmp/preview   # a quick look
gokt test
```

The pictures here are reduced to 256 colours to keep the files small.

## Kotlin® and the Go it becomes

The vector and the panel (`geometry/Vec3.kt`, `geometry/Shapes.kt`):

```kotlin
infix fun reflectedBy(n: Vec3): Vec3 = this - 2.0 * (this dot n) * n    // d - 2 (d·n) n
fun point(u: Double, v: Double): Vec3 = corner + u * a + v * b
val determinant = a cross b dot -ray.direction                          // (a × b) · -d
```

```go
func (v Vec3) ReflectedBy(n Vec3) Vec3 {
	return v.Minus(Double_times(2.0*v.Dot(n), n))
}

func (p *Panel) Point(u float64, v float64) Vec3 {
	return p.Corner.Plus(Double_times(u, p.A)).Plus(Double_times(v, p.B))
}

determinant := p.A.Cross(p.B).Dot(ray.Direction.UnaryMinus())
```

A named infix function binds weaker than arithmetic and stronger than comparisons, so `a cross b dot c < 0.0` is `((a cross b) dot c) < 0.0`. `Vec3Test.kt` holds these rules as tests.

## How it works

A path starts at the eye, meets the nearest thing and goes on in a random direction that the material makes likely, until it reaches the lamp or the sky. From every point there is also a look at a random point of the lamp. A light limit on caustic paths and an end after 16 bounces make the result slightly darker than the truth. Every pixel has its own random numbers, so a picture is the same in every run and with any number of goroutines. On another processor type the last digits may differ, because Go may fuse `a*b + c`.

## Lines of code

Without blank lines and comments, counted by `scripts/loc.sh`:

| Part | Kotlin® | generated Go |
|---|---:|---:|
| geometry | 116 | 317 |
| tracer | 256 | 631 |
| scenes and main | 54 | 49 |
| total | 426 | 997 |
| tests (23) | 317 | |

## Numbers

One picture (1280 x 720, 256 paths per pixel) takes 16.5 to 17.3 seconds on a Ryzen 7 3700X (8 cores); the quick look (`--width 480 --grid 4`) takes about one second for all three. These are times with typical machine noise. See the [overview](../README.md) for all projects.

## Differences and limits

- The vectors, colours, rays and hits are Go struct values. A path allocates one object per bounce (`Surface`).
- The generated Go is more than twice as long as the Kotlin®: each value class gets a constructor and `String`, `Equals` and `HashCode`.
- Some expressions come out longer than by hand: `direction.y.coerceAtLeast(0.0)` becomes an `if` with two temporaries, and `horizon to zenith mix t` builds a pair on the heap.
