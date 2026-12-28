# The load scenarios of scripts/bench.sh and scripts/pprof.sh (sourced, not run).
# name -> loadgen arguments (the payload size is part of the name where it is not 256 B)
declare -A ARGS=(
  [pub-q0]="-scenario pub -qos 0 -pubs 4"
  [pubsub-q0]="-scenario pubsub -qos 0"
  [pubsub-q1]="-scenario pubsub -qos 1"
  [pubsub-q2]="-scenario pubsub -qos 2"
  [pubsub-q0-16B]="-scenario pubsub -qos 0 -size 16"
  [pubsub-q0-4KiB]="-scenario pubsub -qos 0 -size 4096"
  [pubsub-q1-16B]="-scenario pubsub -qos 1 -size 16"
  [pubsub-q1-4KiB]="-scenario pubsub -qos 1 -size 4096"
  [fanout-q0]="-scenario fanout -qos 0 -subs 100"
  [fanout-q1]="-scenario fanout -qos 1 -subs 100"
  [fanin-q0]="-scenario fanin -qos 0 -pubs 100"
  [fanin-q1]="-scenario fanin -qos 1 -pubs 100"
  [fanin-q1-window-64]="-scenario fanin -qos 1 -pubs 100" # *-window-64: mochi-ref with the in-flight limit of gokt-mqqt (bench.sh)
  [pubsub-q2-window-64]="-scenario pubsub -qos 2"
  [fanout-q1-window-64]="-scenario fanout -qos 1 -subs 100"
  [shared-q1]="-scenario shared -qos 1 -subs 5"
  [retained]="-scenario retained -count 10000 -subs 10"
  [idle-10k]="-scenario idle -conns 10000"
)
ALL="pub-q0 pubsub-q0 pubsub-q1 pubsub-q2 pubsub-q0-16B pubsub-q0-4KiB pubsub-q1-16B pubsub-q1-4KiB fanout-q0 fanout-q1 fanin-q0 fanin-q1 fanin-q1-window-64 pubsub-q2-window-64 fanout-q1-window-64 shared-q1 retained idle-10k persistent"
