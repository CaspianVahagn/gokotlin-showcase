# 3d-transform

A cube, a pyramid and the Utah teapot, turned with vectors and quaternions, written in Kotlin® for gokt, a compiler that turns Kotlin® source code into Go. It tries to show `infix` functions, operators and floating point math. The window, the panel and the text come from the Go libraries gogpu and gg; everything about space is Kotlin® in this project: vectors, quaternions, Bezier patches, perspective, z-buffer and light. It has no original program to compare with.

![All three](pictures/all.png)

| | |
|---|---|
| ![Cube](pictures/cube.png) | ![Pyramid](pictures/pyramid.png) |
| ![Teapot, not turned](pictures/teapot-0.png) | ![60 degrees around y](pictures/teapot-y60.png) |
| ![130 degrees around x](pictures/teapot-x130.png) | ![120 degrees around (1, 1, 1)](pictures/teapot-xyz120.png) |

## Run and test

Needs Go 1.27, JDK 25 and the compiler `gokt`.

```bash
gokt run                                                                  # the window
gokt run -- -show teapot -axis 1,1,1 -angle 120 -screenshot teapot.png    # no window: one picture, drawn on the CPU
gokt test
```

The sliders set the axis and the angle, "Turn" switches the turning on and off, the keys 1 to 4 choose the object, space is "Turn", escape quits. The white arrow is the axis, the red, green and blue ones are x, y and z of the object.

## Kotlin® and the Go it becomes

Hamilton's product and the rotation (`space/Quaternion.kt`):

```kotlin
operator fun times(o: Quaternion): Quaternion =
    w * o.w - (v dot o.v) + (w * o.v + o.w * v + (v cross o.v))

infix fun Vec3.rotatedBy(q: Quaternion): Vec3 = (q * (0.0 + this) * q.conjugate).v
```

```go
func (q Quaternion) Times_Quaternion(o Quaternion) Quaternion {
	return Double_plus_Double_Vec3(q.W*o.W-q.V.Dot(o.V), Double_times_Double_Vec3(q.W, o.V).Plus(Double_times_Double_Vec3(o.W, q.V)).Plus(q.V.Cross(o.V)))
}

func Vec3_rotatedBy(v Vec3, q Quaternion) Vec3 {
	return q.Times_Quaternion(Double_plus_Double_Vec3(0.0, v)).Times_Quaternion(q.Conjugate()).V
}
```

A number plus a vector is a quaternion, so the product is written as in a book. `q * p` turns by p first and then by q. `QuaternionTest.kt` checks Hamilton's rules and compares the quaternion with the matrix of Rodrigues.

## How it works

What is in front is decided by a z-buffer, because the arrows go through the objects. There are 2 x 2 samples per pixel, and goroutines draw a band of lines each. The teapot is Martin Newell's data set in the form GLUT made known; the control points were written down from memory, not copied from a file, and were not compared with a published file.

## Lines of code

Without blank lines and comments, counted by `scripts/loc.sh`:

| Part | Kotlin® | generated Go |
|---|---:|---:|
| vectors, quaternions | 80 | 257 |
| shapes | 156 | 427 |
| rasteriser | 115 | 286 |
| panel and window | 212 | 482 |
| demo | 172 | 372 |
| total | 735 | 1824 |
| tests (29) | 428 | |

The numbers of all projects are in the [overview](../README.md).

## Differences and limits

- The generated Go is about two and a half times as long as the Kotlin®: constructors, `String`, `Equals` and `HashCode` of the value classes, and names such as `Double_plus_Double_Vec3` for operators on `Double`.
- While something turns, the picture is made on the CPU for every frame and uses several cores. When nothing moves it is not made again.
- There is no anti-aliasing beyond the 2 x 2 samples and no texture mapping.
