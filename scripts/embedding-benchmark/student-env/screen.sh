#!/usr/bin/env bash
# Control 7.4: N's general screen (27 tasks of MTEB(eng, v2), every task type) of one model directory at the four
# widths, on one GPU, detached by the caller: screen.sh <name> <model directory> <gpu 1..7>
# Scores: student/screen/mteb_scores/b3-<name>.w0.jsonl. A reported figure without a threshold.
# The script runs through without_cudnn_attention.py: the cuDNN attention backend fails on this host's driver (the
# first start of the screen ended so after 72 seconds on four GPUs), and the harness embeds without it as well.
set -uo pipefail
NAME=$1 MODEL=$2 GPU=$3
source /mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student/env/paths.sh
SUBSET27="ArguAna,SCIDOCS,FiQA2018,ClimateFEVERHardNegatives,CQADupstackGamingRetrieval,Banking77Classification,MassiveIntentClassification,MTOPDomainClassification,AmazonCounterfactualClassification,TweetSentimentExtractionClassification,ToxicConversationsClassification,TwentyNewsgroupsClustering.v2,MedrxivClusteringS2S.v2,BiorxivClusteringP2P.v2,TwitterSemEval2015,TwitterURLCorpus,AskUbuntuDupQuestions,BIOSSES,SICK-R,STS12,STS13,STS14,STS15,STS17,STS22.v2,STSBenchmark,SummEvalSummarization.v2"
mkdir -p -m 0700 $S/screen
# The tasks' datasets are read, offline, from the prepared copies in the environment's own datasets cache (the
# launcher env/python.sh sets it; all 27 are there); embeddings, results and scores are written under student/screen.
GPU_CWD=$SRC exec bash $S/env/gpu.sh screen-$NAME $GPU quality $S/env/without_cudnn_attention.py $SRC/eval/mteb_multidim.py --kind st --model $MODEL --name b3-$NAME \
  --dims 768,512,256,128 --worker 0 --num-workers 1 --batch-size 16 --max-seq-length 8192 --dtype bfloat16 \
  --tasks "$SUBSET27" --exclude-tasks "" --text-only \
  --cache-root $S/screen/emb_cache --results-root $S/screen/mteb_results --scores-dir $S/screen/mteb_scores
