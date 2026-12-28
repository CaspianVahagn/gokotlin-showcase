# Threads and the engine

## Threads

```mermaid
flowchart LR
    subgraph UI["main goroutine: gogpu and gg"]
        input[mouse and keys] --> view[View: aim, charge, timeline] --> frame[draw a frame]
    end
    subgraph SIM["simulation goroutine, 120 ticks per second"]
        game[Game: rules, levels] --> world[World: broad phase, narrow phase, solver]
    end
    input -- "stale" --> pacer
    subgraph PACE["pacer goroutine"]
        pacer[at most 60 requests per second]
    end
    pacer -- "requestRedraw" --> frame
    input -- "Command: Fire, NextLevel, Restart (Chan, 64)" --> game
    world -- "Snapshot: immutable, one per tick (Chan, 16)" --> view
    world -- "Hit: dropped when full (Chan, 64)" --> view
```

- The simulation goroutine alone owns the world. The UI never sees a body, only a `Snapshot`, a list of struct values.
- Every tick has its place on the simulation's clock, and the UI shows the world two ticks (17 ms) late, between the two ticks around that moment. So the motion is even at
  every frame rate, whenever a tick was computed. A UI that is slower than 16 ticks loses the oldest snapshots and never blocks the simulation.
- A simulation that falls behind by more than four ticks goes on from now: the game runs slower for a moment instead of jumping.
- The mouse, a snapshot and an animation only mark the picture as out of date. The `Pacer` alone asks gogpu for frames, evenly spaced: a thousand moves
  between two frames are one frame, with the last position.
- When everything rests, the simulation waits for a command: no ticks, no snapshots, no frames.
- Closing the window cancels the context; the window waits until the simulation has closed its channel.

## The engine

`physics.engine` knows nothing of the UI and the game. Shapes: circle and box. One tick:

1. Broad phase: the bodies sorted by their left edge, swept once.
2. Narrow phase: circle and circle, circle and box, box and box (separating axis theorem, contact clipped to two points).
3. Solver: sequential impulses with friction, warm started, four substeps. Contacts are damped springs, and a second run without the spring takes out
   the speed that pushing apart has added.
4. Bodies outside the bounds are removed. Bodies that touch and rest for half a second fall asleep together.

A tick is split into up to eight collision passes, so that no body moves more than half of the thinnest half width between two of them. Faster bodies are slowed down
to that limit (`World.maxSpeed`), so nothing tunnels. The same input gives the same snapshots.
