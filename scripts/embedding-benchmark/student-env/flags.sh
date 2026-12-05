# The trainer's flags of the student unit's runs (sourced after paths.sh; T is the training directory).
# N's flags of its K and LK runs, with --max-len 2048 and --positive-k 1 (the plan's section 4).
common_flags() {
  echo --student eg2 --init $START --corpus $T/corpus/corpus.parquet --dims 768,512,256,128 --tau-teacher 0.05 --tau-student 0.05 \
       --kl-weight 1 --mse-weight 5 --pointwise-weight 0 --anchor-pointwise-weight 0 --warmup-frac 0.05 \
       --pairs 256 --docs 512 --sym 256 --cls 128 --clu 128 --token-budget 102400 --max-len 2048 --token-cache $T/tokcache \
       --positive-k 1 --label-tau 0.05
}
target_flags() {
  echo --teacher $T/teacher.f16.npy --block-teacher symmetric=$T/anchors.f16.npy --block-teacher classification=$T/anchors.f16.npy \
       --block-teacher clustering=$T/anchors.f16.npy --retrieval-kl-weight 1 --retrieval-mse-weight 0
}
# arm_flags <K|LK|LK128>: the arm's width weights and the weight of the contrastive term
arm_flags() {
  case $1 in
    K) echo --dim-weights 1,1,2,2 --label-weight 0;;
    LK) echo --dim-weights 1,1,2,2 --label-weight 1;;
    LK128) echo --dim-weights 1,1,1,4 --label-weight 1;;
    *) echo "unknown arm $1" >&2; return 2;;
  esac
}
