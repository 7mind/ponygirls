# Paths of the student unit's runs (sourced by its launchers). Private text lives under S only.
S=/mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student
B=/mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark
W=/home/pavel/work/flakes/ponygirls/.worktrees/wt-ponygirls-em-b3/scripts/embedding-benchmark
SRC=$S/src
START=/mnt/jade-locust/pshirshov/ptxtest/data/runs/m3/M3-F1-eg2-w2-anchorC-mse5-s1/model
STOCK=/mnt/jade-locust/pshirshov/hf_home/hub/models--google--embeddinggemma-2/snapshots/914f7f89142e33e77833254d9c9b90c3cef7303b
REFERENCE=/mnt/jade-locust/pshirshov/hf_home/hub/models--Qwen--Qwen3-Embedding-8B/snapshots/1d8ad4ca9b3dd8059ad90a75d4983776a23d44af
WRITER=/mnt/jade-locust/pshirshov/ptxtest-nemotron3-20261022/nex326-vertical-labels-20261113/models/Qwen__Qwen3-30B-A3B-Instruct-2507
# The judges of the final test beside the first (the writer's model): of another family, and the one printed beside.
JUDGE_OTHER_FAMILY=$B/models/mistralai__Mistral-Small-4-119B-2603
JUDGE_BESIDE=$B/models/Qwen__Qwen3.8-27B
M3C=/mnt/jade-locust/pshirshov/ptxtest/data/m3/corpus.parquet
M3T=/mnt/jade-locust/pshirshov/ptxtest/data/m3/teacher/teacher.f16.npy
