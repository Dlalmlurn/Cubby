#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

create_labels() {
  local color=$1 label
  shift
  for label in "$@"; do
    gh label create "$label" --color "$color" --force
  done
}

create_labels d73a4a Bug
create_labels cfd3d7 误报
create_labels 0e8a16 任务 需求变更
create_labels 5319e7 来源:{CI,代码评审,系统测试}
create_labels 1d76db 状态/{已提交,已确认,已解决,已关闭,重新打开}
create_labels b60205 严重程度/{致命,严重,一般,轻微}
create_labels fbca04 优先级/{高,中,低}
create_labels 006b75 模块/{A..J} 模块/公共
create_labels 0052cc 迭代/{第1次,第2次}
create_labels c5def5 轮次/{第1轮,第2轮}
