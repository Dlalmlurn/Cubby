#!/usr/bin/env bash
set -euo pipefail

# Cubby 虚拟驿站多合一初始化脚本（仅用于本地开发、联调与演示）
# 幂等写入覆盖 A-J 全模块的模拟数据，默认不误伤手工录入记录。

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
COMPOSE_FILE="$ROOT_DIR/deploy/docker-compose.yml"
HEALTH_URL="${CUBBY_HEALTH_URL:-http://127.0.0.1:8080/api/health}"

MODE="seed"
DO_UP=0
SHELVES="01 02 03 04 05"
LAYERS=4
CSV_OUT=""

usage() {
  cat <<'EOF'
用法: ./scripts/virtual-station.sh [选项]

默认行为（无参数）:
  自动确认 Docker 服务就绪，生成 20 个库位、6 条资费、2 名工作人员、4 名模拟学生、
  17 件覆盖各状态的模拟包裹、5 笔寄件订单、异常记录、拒收申请、占位照片与通知消息。
  初始化和清理需要 jq 和三个可写照片卷（#82）。请在环境变量或 deploy/.env 配置
  CUBBY_DEV_OPER_PASSWORD 或 CUBBY_DEV_DEVICE_SECRET，用于在本机 8080 上传出库照片。
  所有模拟业务数据使用 virt_ / VIRT / JS9900 前缀，重复运行幂等，不影响手工数据。

选项:
  --up                 先执行 docker compose up -d 并等待后端健康检查就绪
  --shelves-only       仅初始化货架库位（默认 01-05 号架各 1-4 层），不灌业务数据
  --export-csv [路径]  导出符合 G03 批量导入格式的 CSV（默认 ./shelves-demo.csv）
  --verify             用 OP01 回读 5 张虚拟照片并核对顺丰浙江文件试算
  --clean              清除虚拟业务记录、学生和占位图，保留库位、资费和工作人员
  --shelves "01 02"    自定义货架号列表（空格分隔，默认 "01 02 03 04 05"）
  --layers N           自定义每个货架层数（正整数，默认 4）
  -h, --help           显示此帮助
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --up)
      DO_UP=1
      shift
      ;;
    --shelves-only)
      MODE="shelves"
      shift
      ;;
    --export-csv)
      MODE="csv"
      if [[ $# -ge 2 && "$2" != -* ]]; then
        CSV_OUT="$2"
        shift 2
      else
        CSV_OUT="$ROOT_DIR/shelves-demo.csv"
        shift
      fi
      ;;
    --clean|--verify)
      MODE="${1#--}"
      shift
      ;;
    --shelves|--layers)
      if [[ -z "${2:-}" || "$2" == -* ]]; then
        echo "$1 缺少参数" >&2
        exit 2
      fi
      if [[ "$1" == --shelves ]]; then SHELVES="$2"; else LAYERS="$2"; fi
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "未知参数: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

if ! [[ "$LAYERS" =~ ^[1-9][0-9]*$ ]]; then
  echo "层数必须为正整数: $LAYERS" >&2
  exit 2
fi

read -r -a shelf_list <<< "$SHELVES"
if (( ${#shelf_list[@]} == 0 )); then
  echo "货架号不能为空" >&2
  exit 2
fi

if [[ "$MODE" == "csv" ]]; then
  {
    printf '货架号,层号\n'
    for shelf in "${shelf_list[@]}"; do
      for ((layer = 1; layer <= LAYERS; layer++)); do
        printf '%s,%d\n' "$shelf" "$layer"
      done
    done
  } > "$CSV_OUT"
  echo "已导出库位导入 CSV: $CSV_OUT"
  exit 0
fi

compose() {
  docker compose -f "$COMPOSE_FILE" "$@"
}

psql_exec() {
  compose exec -T postgres psql -v ON_ERROR_STOP=1 -U cubby -d cubby "$@"
}

ensure_services() {
  local running
  running="$(compose ps --services --status running 2>/dev/null || true)"
  if [[ "$DO_UP" -eq 1 ]] || ! grep -qx 'postgres' <<< "$running" || ! grep -qx 'server' <<< "$running"; then
    echo "正在启动 Docker Compose 服务..."
    compose up -d
  fi

  echo "等待后端健康检查就绪 ($HEALTH_URL)..."
  for _ in $(seq 1 40); do
    if curl --noproxy '*' -fsS --max-time 3 "$HEALTH_URL" >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  echo "后端健康检查超时，请检查: docker compose -f deploy/docker-compose.yml logs server" >&2
  exit 1
}

seed_shelves() {
  local sql="INSERT INTO shelf_location(shelf_no, layer_no) VALUES "
  local first=1
  for shelf in "${shelf_list[@]}"; do
    for ((layer = 1; layer <= LAYERS; layer++)); do
      if [[ $first -eq 0 ]]; then sql+=","; fi
      sql+="('${shelf//\'/\'\'}',${layer})"
      first=0
    done
  done
  sql+=" ON CONFLICT (shelf_no, layer_no) DO NOTHING;"
  psql_exec -q -c "$sql"
}

# TC-A01-04 / TC-A03-01 (#85)：64×64 RGB，橙底深色边框，三类照片共用相同字节。
PNG_B64="iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAIAAAAlC+aJAAAAXElEQVR42u3aMQ0AIAwAwWpAExaqkQWPIIIuDZe8gds/1hytCwCAQsDZ2SIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgDeAcxfgQ8AF+3Y2ZXAQ4kIAAAAASUVORK5CYII="
API_URL="http://127.0.0.1:8080/api"
operator_token=""
device_token=""
staged=""
photo08=""
photo09=""

# TC-F02-01 (#86)：保留学生反馈的归属。Evidence.folder 使用无填充的 Base64URL。
station_photos() {
  compose exec -T server sh -eu -s -- "$1" "$PNG_B64" <<'SH'
    inbound="${CUBBY_PHOTO_DIRECTORY:-/app/photos}"
    feedback="${CUBBY_EXCEPTION_PHOTO_DIRECTORY:-/app/feedback-photos}"
    encode() { printf "%s" "$1" | base64 | tr "+/" "-_" | tr -d "=\n"; }
    folder="$feedback/$(encode virt_p14)/user-$(encode virt_u4)"
    prefix="11111111-1111-4111-8111-00000000000"
    if [ "$1" = seed ]; then
      mkdir -p "$inbound" "$folder"
      printf "%s" "$2" | base64 -d > "$inbound/${prefix}1.png"
      cp "$inbound/${prefix}1.png" "$inbound/${prefix}2.png"
      cp "$inbound/${prefix}1.png" "$folder/${prefix}5.png"
    else
      rm -f "$inbound/${prefix}1.png" "$inbound/${prefix}2.png" "$folder/${prefix}5.png"
    fi
    # 旧版将两张出库图误写到了入库卷。
    rm -f "$inbound/${prefix}3.png" "$inbound/${prefix}4.png"
SH
}

# 凭据优先取当前环境，其次取 Compose 已注入 server 的开发配置。口令和令牌不放在 curl 参数里。
login_station() {
  local password secret
  password="${CUBBY_DEV_OPER_PASSWORD:-$(compose exec -T server printenv CUBBY_DEV_OPER_PASSWORD || true)}"
  if [[ -n "$password" ]]; then
    operator_token="$(printf %s "$password" | jq -Rs '{operId:"OP01", workstationId:"virt_station_seed", credential:.}' |
      login_session operator)" || echo "OP01 上岗失败，请检查 CUBBY_DEV_OPER_PASSWORD。" >&2
  fi
  if [[ "$MODE" == verify ]]; then return 0; fi
  secret="${CUBBY_DEV_DEVICE_SECRET:-$(compose exec -T server printenv CUBBY_DEV_DEVICE_SECRET || true)}"
  if [[ -n "$secret" ]]; then
    device_token="$(printf %s "$secret" | jq -Rs '{deviceId:"KIOSK-01", credential:.}' |
      login_session device)" || echo "KIOSK-01 登录失败，请检查 CUBBY_DEV_DEVICE_SECRET。" >&2
  fi
  if [[ -z "$operator_token" && -z "$device_token" ]]; then
    echo "出库照片需要有效的 CUBBY_DEV_OPER_PASSWORD 或 CUBBY_DEV_DEVICE_SECRET，请核对环境变量或 deploy/.env。" >&2
    return 1
  fi
}

login_session() {
  curl --noproxy '*' -fsS --max-time 15 -H 'Content-Type: application/json' \
    --data-binary @- "$API_URL/$1-sessions" | jq -er '.accessToken | select(type=="string" and length>0)'
}

# TC-B02-04 (#86)：storePhoto 只接受已上架的待取件。单独提交这两件供 HTTP 请求读取，
# 保留原出库记录直到整批数据重建成功，失败时按 RETURNING 结果撤销临时变更。
stage_pickups() {
  psql_exec -qAt <<'SQL'
BEGIN;
WITH old AS (
  SELECT parcel_id, parcel_status, shelved_time
  FROM parcel
  WHERE parcel_id IN ('virt_p08','virt_p09')
    AND (parcel_status <> 0 OR shelved_time IS NULL)
), upd AS (
  UPDATE parcel p
  SET parcel_status = 0,
      shelved_time = COALESCE(p.shelved_time, LOCALTIMESTAMP(0))
  FROM old o
  WHERE p.parcel_id = o.parcel_id
  RETURNING 'restore:' || o.parcel_id || ':' || o.parcel_status || ':' ||
            CASE WHEN o.shelved_time IS NULL THEN 'null' ELSE 'keep' END AS tag
)
SELECT tag FROM upd;
INSERT INTO parcel(parcel_id, carrier_name, waybill_no, recipient_mobile, shelf_no, layer_no,
                   packaging_status, inbound_time, pickup_suffix, keep_hours, expire_time, remind_time,
                   shelved_time, inbound_oper_id)
SELECT id, carrier, bill, mobile, shelf, 3, 0, LOCALTIMESTAMP(0), suffix, 72,
       LOCALTIMESTAMP(0) + INTERVAL '72 hours', LOCALTIMESTAMP(0) + INTERVAL '24 hours',
       LOCALTIMESTAMP(0), 'OP01'
FROM (VALUES
  ('virt_p08','顺丰速运','VIRTSF0008','13800001001','01','0008'),
  ('virt_p09','中通快递','VIRTZT0009','13800001003','02','0009')
) AS v(id, carrier, bill, mobile, shelf, suffix)
ON CONFLICT (parcel_id) DO NOTHING
RETURNING 'remove:' || parcel_id;
COMMIT;
SQL
}

upload_pickup() {
  printf %s "$PNG_B64" | base64 -d |
    curl --noproxy '*' -fsS --max-time 20 -H @<(printf 'Authorization: Bearer %s\n' "$2") \
      -F 'photo=@-;filename=station.png;type=image/png' "$API_URL/parcels/$1/pickup-photo" |
    jq -er 'select(type=="string" and length<=500 and test("^[A-Za-z0-9_-]+[.][A-Za-z0-9_-]{22}$"))' || {
      echo "包裹 $1 上传出库照片失败，请检查服务端照片卷和包裹状态。" >&2
      return 1
    }
}

previous_pickups() {
  psql_exec -qAt -c "SELECT photo_ref FROM pickup_record WHERE parcel_id IN ('virt_p08','virt_p09') AND photo_ref IS NOT NULL"
}

# 只清除这两件引用的、字节与脚本占位图一致的随机文件。跳过旧版裸文件名。
remove_pickup_photos() {
  local names
  names="$(printf '%s\n' "$@" | jq -Rr '
    select(test("^[A-Za-z0-9_-]+[.][A-Za-z0-9_-]{22}$")) |
    split(".")[0] | gsub("-";"+") | gsub("_";"/") | @base64d | split("|") |
    select(.[1]=="virt_p08" or .[1]=="virt_p09") | .[0] | select(test("^[a-f0-9-]{36}[.]png$"))')"
  [[ -n "$names" ]] || return 0
  compose exec -T server sh -eu -s -- "$names" "$PNG_B64" <<'SH'
    dir="${CUBBY_PICKUP_PHOTO_DIRECTORY:-/app/outbound-photos}"
    printf "%s\n" "$1" | while IFS= read -r name; do
      if printf "%s" "$2" | base64 -d | cmp -s - "$dir/$name"; then
        rm -f "$dir/$name"
      fi
    done
SH
}

# 第一项是失败后要撤销的暂存行，其余为未被最终记录引用的出库照片。
finish_photos() {
  local sessions
  [[ -n "$operator_token$device_token" ]] || return 0
  sessions="$(printf '%s\n' "$operator_token" "$device_token" | jq -Rr '
    select(length>0) | split(".")[1] | gsub("-";"+") | gsub("_";"/") | @base64d | fromjson | .sid')"
  psql_exec -q -v sessions="$sessions" -v staged="$1" <<'SQL'
BEGIN;
DELETE FROM auth_session WHERE session_id::text = ANY(string_to_array(:'sessions', E'\n'));
UPDATE parcel p
SET parcel_status = split_part(t.entry, ':', 3)::int,
    shelved_time = CASE WHEN split_part(t.entry, ':', 4) = 'null' THEN NULL ELSE p.shelved_time END
FROM unnest(string_to_array(:'staged', E'\n')) AS t(entry)
WHERE split_part(t.entry, ':', 1) = 'restore'
  AND p.parcel_id = split_part(t.entry, ':', 2);
DELETE FROM parcel WHERE 'remove:' || parcel_id = ANY(string_to_array(:'staged', E'\n'));
COMMIT;
SQL
  if (( $# > 1 )); then remove_pickup_photos "${@:2}"; fi
}

clean_virtual_data() {
  psql_exec -q <<'SQL'
BEGIN;
DELETE FROM notice_message WHERE event_key LIKE 'virt:%'
  OR starts_with(parcel_id,'virt_') OR starts_with(order_id,'virt_');
DELETE FROM exception_event WHERE starts_with(parcel_id,'virt_');
DELETE FROM refusal_request WHERE starts_with(parcel_id,'virt_');
DELETE FROM retention_sms WHERE starts_with(parcel_id,'virt_');
DELETE FROM pickup_record WHERE starts_with(parcel_id,'virt_');
DELETE FROM inbound_photo WHERE starts_with(parcel_id,'virt_');
DELETE FROM send_order WHERE starts_with(order_id,'virt_');
DELETE FROM parcel WHERE starts_with(parcel_id,'virt_');
DELETE FROM auth_session WHERE starts_with(user_id,'virt_');
DELETE FROM verification_code WHERE starts_with(original_user_id,'virt_');
DELETE FROM user_account WHERE starts_with(user_id,'virt_');
UPDATE shelf_location s
SET stored_count = (
  SELECT count(*) FROM parcel p
  WHERE p.shelf_no = s.shelf_no AND p.layer_no = s.layer_no AND p.is_occupying
);
COMMIT;
SQL
}

seed_virtual_station() {
  psql_exec -q -v photo08="$photo08" -v photo09="$photo09" <<'SQL'
BEGIN;
SET TIME ZONE 'Asia/Shanghai';

-- 1. 工作人员补充（OP02 复用 OP01 口令哈希，方便直接演示交班/多经办人）
INSERT INTO operator(oper_id, oper_name) VALUES
  ('OP01', '值班员'),
  ('OP02', '林悦')
ON CONFLICT (oper_id) DO NOTHING;

INSERT INTO operator_credential(oper_id, password_hash)
SELECT 'OP02', password_hash FROM operator_credential WHERE oper_id = 'OP01'
ON CONFLICT (oper_id) DO NOTHING;

-- 2. 模拟学生账户
INSERT INTO user_account(user_id, user_name, mobile) VALUES
  ('virt_u1', '林知夏', '13800001001'),
  ('virt_u2', '周景行', '13800001002'),
  ('virt_u3', '许清然', '13800001003'),
  ('virt_u4', '陆明川', '13800001004')
ON CONFLICT (user_id) DO UPDATE
SET user_name = EXCLUDED.user_name, mobile = EXCLUDED.mobile;

-- 3. TC-G02-01 / TC-D01-02 (#87)：仅停用旧脚本的顺丰全国文件固定价，保留历史引用。
UPDATE tariff_standard SET is_enabled = FALSE
WHERE is_enabled AND carrier_name = '顺丰速运'
  AND apply_condition = '{"region":"全部","itemType":"文件"}'
  AND billing_rule = '{"mode":"FIXED","price":"15.00"}'
  AND EXISTS (
    SELECT 1 FROM tariff_standard
    WHERE is_enabled AND carrier_name = '顺丰速运'
      AND apply_condition = '{"region":"浙江省","itemType":"全部"}'
      AND billing_rule = '{"mode":"STEP","firstKg":"1.000","firstPrice":"12.00","stepKg":"1.000","stepPrice":"2.00"}'
  );

-- G-R9：同一公司地区和物品范围均有交集时，不叠加启用新资费。
INSERT INTO tariff_standard(carrier_name, apply_condition, billing_rule, is_enabled)
SELECT v.carrier_name, v.apply_condition, v.billing_rule, TRUE
FROM (VALUES
  ('顺丰速运', '{"region":"浙江省","itemType":"全部"}', '{"mode":"STEP","firstKg":"1.000","firstPrice":"12.00","stepKg":"1.000","stepPrice":"2.00"}'),
  ('顺丰速运', '{"region":"江苏省","itemType":"全部"}', '{"mode":"FIXED","price":"15.00"}'),
  ('中通快递', '{"region":"浙江省","itemType":"全部"}', '{"mode":"STEP","firstKg":"1.000","firstPrice":"8.00","stepKg":"1.000","stepPrice":"1.50"}'),
  ('圆通速递', '{"region":"上海市","itemType":"全部"}', '{"mode":"STEP","firstKg":"1.000","firstPrice":"9.00","stepKg":"1.000","stepPrice":"2.00"}'),
  ('京东物流', '{"region":"全部","itemType":"全部"}',   '{"mode":"STEP","firstKg":"1.000","firstPrice":"10.00","stepKg":"1.000","stepPrice":"2.50"}'),
  ('EMS',      '{"region":"全部","itemType":"文件"}',   '{"mode":"FIXED","price":"12.00"}')
) AS v(carrier_name, apply_condition, billing_rule)
WHERE NOT EXISTS (
  SELECT 1 FROM tariff_standard t
  WHERE t.carrier_name = v.carrier_name
    AND t.is_enabled
    AND CASE WHEN pg_input_is_valid(t.apply_condition, 'jsonb') THEN
      (t.apply_condition::jsonb->>'region' IN ('全部', v.apply_condition::jsonb->>'region')
       OR v.apply_condition::jsonb->>'region' = '全部')
      AND (t.apply_condition::jsonb->>'itemType' IN ('全部', v.apply_condition::jsonb->>'itemType')
       OR v.apply_condition::jsonb->>'itemType' = '全部')
    END
);

-- 4. 清理旧的虚拟业务记录后重建，保证时间基准始终贴合当前时刻
DELETE FROM notice_message WHERE event_key LIKE 'virt:%'
  OR starts_with(parcel_id,'virt_') OR starts_with(order_id,'virt_');
DELETE FROM exception_event WHERE starts_with(parcel_id,'virt_');
DELETE FROM refusal_request WHERE starts_with(parcel_id,'virt_');
DELETE FROM retention_sms WHERE starts_with(parcel_id,'virt_');
DELETE FROM pickup_record WHERE starts_with(parcel_id,'virt_');
DELETE FROM inbound_photo WHERE starts_with(parcel_id,'virt_');
DELETE FROM send_order WHERE starts_with(order_id,'virt_');
DELETE FROM parcel WHERE starts_with(parcel_id,'virt_');

-- 5. 包裹（17 件，覆盖 A 待上架 / A 在架 / B 已出库 / C 滞留超期 / F 异常 / I 拒收退回）
WITH t AS (SELECT LOCALTIMESTAMP(0) AS now_ts)
INSERT INTO parcel(
  parcel_id, carrier_name, waybill_no, recipient_mobile, recipient_id,
  shelf_no, layer_no, packaging_status, inbound_time, pickup_suffix,
  parcel_status, keep_hours, expire_time, remind_time, shelved_time, is_occupying,
  exception_type, exception_record, exception_status, responsible_party,
  return_reason, return_time, inbound_oper_id
)
SELECT
  v.parcel_id, v.carrier_name, v.waybill_no, v.recipient_mobile, v.recipient_id,
  v.shelf_no, v.layer_no, v.packaging_status, v.inbound_time, v.pickup_suffix,
  v.parcel_status, 72,
  v.inbound_time + INTERVAL '72 hours',
  v.inbound_time + INTERVAL '24 hours',
  v.shelved_time, v.is_occupying,
  v.exception_type, v.exception_record, v.exception_status, v.responsible_party,
  v.return_reason, v.return_time, v.inbound_oper_id
FROM t, (VALUES
  -- [A 待上架 2 件]
  ('virt_p01', '顺丰速运', 'VIRTSF0001', '13800001001', 'virt_u1', '01', 1, 0,
   LOCALTIMESTAMP(0) - INTERVAL '25 minutes', '0001', 0, NULL, FALSE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP01'),
  ('virt_p02', '京东物流', 'VIRTJD0002', '13800001002', 'virt_u2', '01', 2, 1,
   LOCALTIMESTAMP(0) - INTERVAL '18 minutes', '0002', 0, NULL, FALSE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP01'),

  -- [A/B 正常在架待取 5 件]
  ('virt_p03', '中通快递', 'VIRTZT0003', '13800001001', 'virt_u1', '01', 1, 0,
   LOCALTIMESTAMP(0) - INTERVAL '3 hours', '0003', 0, LOCALTIMESTAMP(0) - INTERVAL '2 hours 50 minutes', TRUE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP01'),
  ('virt_p04', '圆通速递', 'VIRTYT0004', '13800001002', 'virt_u2', '02', 1, 0,
   LOCALTIMESTAMP(0) - INTERVAL '2 hours 30 minutes', '0004', 0, LOCALTIMESTAMP(0) - INTERVAL '2 hours 20 minutes', TRUE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP01'),
  ('virt_p05', '韵达快递', 'VIRTYD0005', '13800001003', 'virt_u3', '02', 2, 1,
   LOCALTIMESTAMP(0) - INTERVAL '2 hours', '0005', 0, LOCALTIMESTAMP(0) - INTERVAL '1 hour 50 minutes', TRUE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP02'),
  ('virt_p06', '申通快递', 'VIRTST0006', '13800001004', 'virt_u4', '03', 1, 0,
   LOCALTIMESTAMP(0) - INTERVAL '4 hours', '0006', 0, LOCALTIMESTAMP(0) - INTERVAL '3 hours 45 minutes', TRUE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP02'),
  ('virt_p07', '极兔速递', 'VIRTJT0007', '13800001999', NULL,      '03', 2, 0,
   LOCALTIMESTAMP(0) - INTERVAL '5 hours', '0007', 0, LOCALTIMESTAMP(0) - INTERVAL '4 hours 40 minutes', TRUE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP01'),

  -- [B 今日已出库 3 件：自助本人 / 柜台代取 / 漏扫补登]
  ('virt_p08', '顺丰速运', 'VIRTSF0008', '13800001001', 'virt_u1', '01', 3, 0,
   LOCALTIMESTAMP(0) - INTERVAL '6 hours', '0008', 2, LOCALTIMESTAMP(0) - INTERVAL '5 hours 50 minutes', FALSE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP01'),
  ('virt_p09', '中通快递', 'VIRTZT0009', '13800001003', 'virt_u3', '02', 3, 0,
   LOCALTIMESTAMP(0) - INTERVAL '5 hours 30 minutes', '0009', 2, LOCALTIMESTAMP(0) - INTERVAL '5 hours 20 minutes', FALSE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP01'),
  ('virt_p10', '圆通速递', 'VIRTYT0010', '13800001004', 'virt_u4', '03', 3, 0,
   LOCALTIMESTAMP(0) - INTERVAL '7 hours', '0010', 2, LOCALTIMESTAMP(0) - INTERVAL '6 hours 45 minutes', FALSE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP02'),

  -- [C 滞留临期 & 超期 3 件]
  ('virt_p11', '韵达快递', 'VIRTYD0011', '13800001001', 'virt_u1', '04', 1, 0,
   LOCALTIMESTAMP(0) - INTERVAL '36 hours', '0011', 0, LOCALTIMESTAMP(0) - INTERVAL '35 hours 45 minutes', TRUE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP01'),
  ('virt_p12', 'EMS',      'VIRTEMS0012','13800001002', 'virt_u2', '04', 2, 0,
   LOCALTIMESTAMP(0) - INTERVAL '80 hours', '0012', 0, LOCALTIMESTAMP(0) - INTERVAL '79 hours 40 minutes', TRUE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP02'),
  ('virt_p13', '京东物流', 'VIRTJD0013', '13800001003', 'virt_u3', '04', 3, 0,
   LOCALTIMESTAMP(0) - INTERVAL '92 hours', '0013', 0, LOCALTIMESTAMP(0) - INTERVAL '91 hours 30 minutes', FALSE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP01'),

  -- [F 异常件 2 件：待调查破损 / 处理中去向不明]
  ('virt_p14', '顺丰速运', 'VIRTSF0014', '13800001004', 'virt_u4', '05', 1, 1,
   LOCALTIMESTAMP(0) - INTERVAL '12 hours', '0014', 0, LOCALTIMESTAMP(0) - INTERVAL '11 hours 45 minutes', TRUE,
   2, '收件人反馈外箱边角压损，待工作人员调取入库照片核实。', 0, NULL, NULL, NULL, 'OP01'),
  ('virt_p15', '中通快递', 'VIRTZT0015', '13800001001', 'virt_u1', '05', 2, 0,
   LOCALTIMESTAMP(0) - INTERVAL '30 hours', '0015', 0, LOCALTIMESTAMP(0) - INTERVAL '29 hours 45 minutes', TRUE,
   3, '漏扫核查原层与超期区均未找到实物，正在调阅出库机录像。', 1, NULL, NULL, NULL, 'OP02'),

  -- [I 拒收待退 & 已超期退回 2 件]
  ('virt_p16', '圆通速递', 'VIRTYT0016', '13800001002', 'virt_u2', '05', 3, 0,
   LOCALTIMESTAMP(0) - INTERVAL '10 hours', '0016', 0, LOCALTIMESTAMP(0) - INTERVAL '9 hours 50 minutes', TRUE,
   NULL, NULL, NULL, NULL, NULL, NULL, 'OP01'),
  ('virt_p17', '申通快递', 'VIRTST0017', '13800001003', 'virt_u3', '05', 4, 0,
   LOCALTIMESTAMP(0) - INTERVAL '100 hours', '0017', 3, LOCALTIMESTAMP(0) - INTERVAL '99 hours 30 minutes', FALSE,
   NULL, NULL, NULL, NULL, 0, LOCALTIMESTAMP(0) - INTERVAL '2 hours', 'OP02')
) AS v(
  parcel_id, carrier_name, waybill_no, recipient_mobile, recipient_id,
  shelf_no, layer_no, packaging_status, inbound_time, pickup_suffix,
  parcel_status, shelved_time, is_occupying,
  exception_type, exception_record, exception_status, responsible_party,
  return_reason, return_time, inbound_oper_id
);

-- 6. 入库照片（破损件与正常演示件）
INSERT INTO inbound_photo(parcel_id, photo_ref, photo_time) VALUES
  ('virt_p02', '11111111-1111-4111-8111-000000000001.png', LOCALTIMESTAMP(0) - INTERVAL '18 minutes'),
  ('virt_p05', '11111111-1111-4111-8111-000000000002.png', LOCALTIMESTAMP(0) - INTERVAL '2 hours'),
  ('virt_p14', '11111111-1111-4111-8111-000000000001.png', LOCALTIMESTAMP(0) - INTERVAL '12 hours');

-- 7. 出库记录（今日 3 笔）
INSERT INTO pickup_record(parcel_id, picker_id, pickup_method, photo_ref, picker_relation, register_time, oper_id) VALUES
  ('virt_p08', 'virt_u1', 0, :'photo08', 0, LOCALTIMESTAMP(0) - INTERVAL '90 minutes', NULL),
  ('virt_p09', 'virt_u2', 1, :'photo09', 1, LOCALTIMESTAMP(0) - INTERVAL '65 minutes', 'OP01'),
  ('virt_p10', NULL,      3, NULL,       NULL, LOCALTIMESTAMP(0) - INTERVAL '40 minutes', 'OP02');

-- 8. 滞留短信、异常事件与拒收申请
INSERT INTO retention_sms(parcel_id, first_attempt_time, sent_time) VALUES
  ('virt_p11', LOCALTIMESTAMP(0) - INTERVAL '11 hours', LOCALTIMESTAMP(0) - INTERVAL '11 hours');

INSERT INTO exception_event(
  parcel_id, event_time, source, action, user_id, oper_id,
  last_event_id, previous_type, exception_type, text, evidence_refs, pending, handling, responsible_party
) VALUES
  ('virt_p14', LOCALTIMESTAMP(0) - INTERVAL '3 hours', 'USER', 'REPORT', 'virt_u4', NULL,
   NULL, NULL, 2, '包裹外箱边角压损，希望核对入库照片。', ARRAY['11111111-1111-4111-8111-000000000005.png'], 'NONE', NULL, NULL);

WITH first_evt AS (
  INSERT INTO exception_event(
    parcel_id, event_time, source, action, user_id, oper_id,
    last_event_id, previous_type, exception_type, text, evidence_refs, pending, handling, responsible_party
  ) VALUES (
    'virt_p15', LOCALTIMESTAMP(0) - INTERVAL '4 hours', 'CHECK', 'REPORT', NULL, 'OP02',
    NULL, NULL, 3, '滞留核查时原货架 05-2 与超期区均未找到实物。', '{}', 'NONE', NULL, NULL
  ) RETURNING event_id
)
INSERT INTO exception_event(
  parcel_id, event_time, source, action, user_id, oper_id,
  last_event_id, previous_type, exception_type, text, evidence_refs, pending, handling, responsible_party
)
SELECT
  'virt_p15', LOCALTIMESTAMP(0) - INTERVAL '2 hours', 'STAFF', 'INVESTIGATE', NULL, 'OP01',
  event_id, NULL, 3, '已调阅今日自助出库机录像，正在核对同层相近取件码出库记录。', '{}', 'NONE', NULL, NULL
FROM first_evt;

INSERT INTO refusal_request(parcel_id, requested_time, request_source, oper_id) VALUES
  ('virt_p16', LOCALTIMESTAMP(0) - INTERVAL '3 hours', 0, NULL);

-- 9. 寄件订单（5 笔，覆盖 待到站 / 待支付 / 待揽收 / 已揽收 / 已取消）
WITH sf AS (
  SELECT tariff_id FROM tariff_standard
  WHERE carrier_name = '顺丰速运' AND is_enabled
    AND ((pg_input_is_valid(apply_condition, 'jsonb') AND apply_condition::jsonb = '{"region":"浙江省","itemType":"全部"}'::jsonb)
         OR apply_condition = '{"region":"浙江省","itemType":"全部"}')
  ORDER BY tariff_id LIMIT 1
),
zt AS (
  SELECT tariff_id FROM tariff_standard
  WHERE carrier_name = '中通快递' AND is_enabled
    AND ((pg_input_is_valid(apply_condition, 'jsonb') AND apply_condition::jsonb = '{"region":"浙江省","itemType":"全部"}'::jsonb)
         OR apply_condition = '{"region":"浙江省","itemType":"全部"}')
  ORDER BY tariff_id LIMIT 1
),
jd AS (
  SELECT tariff_id FROM tariff_standard
  WHERE carrier_name = '京东物流' AND is_enabled
    AND ((pg_input_is_valid(apply_condition, 'jsonb') AND apply_condition::jsonb = '{"region":"全部","itemType":"全部"}'::jsonb)
         OR apply_condition = '{"region":"全部","itemType":"全部"}')
  ORDER BY tariff_id LIMIT 1
),
ems AS (
  SELECT tariff_id FROM tariff_standard
  WHERE carrier_name = 'EMS' AND is_enabled
    AND ((pg_input_is_valid(apply_condition, 'jsonb') AND apply_condition::jsonb = '{"region":"全部","itemType":"文件"}'::jsonb)
         OR apply_condition = '{"region":"全部","itemType":"文件"}')
  ORDER BY tariff_id LIMIT 1
)
INSERT INTO send_order(
  order_id, sender_id, carrier_name, tariff_id, item_type,
  sender_name, sender_mobile, receiver_name, receiver_mobile, receiver_address,
  estimated_fee, send_code, order_status, order_time,
  arrival_time, identity_result, inspection_result, actual_weight, actual_fee,
  pay_time, waybill_no, collect_time, arrival_limit_hours, arrival_deadline, cancel_reason
)
VALUES
  -- 待到站（可在寄件办理页直接输入 JS99000001 体验现场实名/验视/称重核价）
  ('virt_o01', 'virt_u1', '顺丰速运', (SELECT tariff_id FROM sf), '文件',
   '林知夏', '13800001001', '陈砚秋', '13900002001', '浙江省杭州市西湖区文三路 478 号',
   12.00, 'JS99000001', 0, LOCALTIMESTAMP(0) - INTERVAL '2 hours',
   NULL, NULL, NULL, NULL, NULL,
   NULL, NULL, NULL, 24, (LOCALTIMESTAMP(0) - INTERVAL '2 hours') + INTERVAL '24 hours', NULL),

  -- 已到站待支付
  ('virt_o02', 'virt_u2', '中通快递', (SELECT tariff_id FROM zt), '衣物',
   '周景行', '13800001002', '沈清和', '13900002002', '浙江省宁波市鄞州区天童北路 1200 号',
   8.00, 'JS99000002', 0, LOCALTIMESTAMP(0) - INTERVAL '3 hours',
   LOCALTIMESTAMP(0) - INTERVAL '1 hour', 1, 1, 1.500, 9.50,
   NULL, NULL, NULL, 24, (LOCALTIMESTAMP(0) - INTERVAL '3 hours') + INTERVAL '24 hours', NULL),

  -- 已支付待揽收（已生成运单号，可直接打印快递面单和确认揽收）
  ('virt_o03', 'virt_u3', '京东物流', (SELECT tariff_id FROM jd), '数码',
   '许清然', '13800001003', '顾知远', '13900002003', '上海市浦东新区张江高科技园区科苑路 88 号',
   10.00, 'JS99000003', 1, LOCALTIMESTAMP(0) - INTERVAL '5 hours',
   LOCALTIMESTAMP(0) - INTERVAL '4 hours', 1, 1, 1.800, 12.50,
   LOCALTIMESTAMP(0) - INTERVAL '3 hours 30 minutes', 'VIRTSEND0003', NULL,
   24, (LOCALTIMESTAMP(0) - INTERVAL '5 hours') + INTERVAL '24 hours', NULL),

  -- 已揽收
  ('virt_o04', 'virt_u4', 'EMS', (SELECT tariff_id FROM ems), '文件',
   '陆明川', '13800001004', '苏闻笛', '13900002004', '北京市海淀区中关村大街 27 号',
   12.00, 'JS99000004', 2, LOCALTIMESTAMP(0) - INTERVAL '8 hours',
   LOCALTIMESTAMP(0) - INTERVAL '7 hours', 1, 1, 0.350, 12.00,
   LOCALTIMESTAMP(0) - INTERVAL '6 hours 30 minutes', 'VIRTSEND0004', LOCALTIMESTAMP(0) - INTERVAL '2 hours',
   24, (LOCALTIMESTAMP(0) - INTERVAL '8 hours') + INTERVAL '24 hours', NULL),

  -- 用户主动取消
  ('virt_o05', 'virt_u1', '圆通速递', NULL, '日用品',
   '林知夏', '13800001001', '唐书宁', '13900002005', '江苏省南京市鼓楼区汉口路 22 号',
   NULL, 'JS99000005', 3, LOCALTIMESTAMP(0) - INTERVAL '6 hours',
   NULL, NULL, NULL, NULL, NULL,
   NULL, NULL, NULL, 24, (LOCALTIMESTAMP(0) - INTERVAL '6 hours') + INTERVAL '24 hours', 0);

-- 10. 站内通知消息
INSERT INTO notice_message(event_key, recipient_id, parcel_id, order_id, title, content, created_time) VALUES
  ('virt:inbound:p03',   'virt_u1', 'virt_p03', NULL, '包裹已上架待取', '您的中通快递包裹已上架，取件码 01-1-0003，请及时取件。', LOCALTIMESTAMP(0) - INTERVAL '2 hours 50 minutes'),
  ('virt:retention:p11', 'virt_u1', 'virt_p11', NULL, '包裹滞留提醒',   '您的韵达快递包裹（04-1-0011）已存放超过 24 小时，请在保管截止前领取。', LOCALTIMESTAMP(0) - INTERVAL '11 hours'),
  ('virt:pay:o02',       'virt_u2', NULL, 'virt_o02', '寄件订单待支付', '寄件单 JS99000002 已核价 9.50 元，请尽快完成支付。', LOCALTIMESTAMP(0) - INTERVAL '1 hour'),
  ('virt:collect:o04',   'virt_u4', NULL, 'virt_o04', '寄件已揽收',     '您的 EMS 寄件（运单号 VIRTSEND0004）已完成交接揽收。', LOCALTIMESTAMP(0) - INTERVAL '2 hours');

-- 11. 依据真实在架占用记录重算每层存放数量
UPDATE shelf_location s
SET stored_count = (
  SELECT count(*) FROM parcel p
  WHERE p.shelf_no = s.shelf_no AND p.layer_no = s.layer_no AND p.is_occupying
);

COMMIT;
SQL
}

operator_api() {
  curl --noproxy '*' -fsS --max-time 10 -H @<(printf 'Authorization: Bearer %s\n' "$operator_token") \
    "$API_URL/$1" "${@:2}"
}

# 回归 TC-A01-04 / TC-A03-01 (#85)、TC-B02-04 / TC-F02-01 (#86)、TC-G02-01 / TC-D01-02 (#87)。
verify_station() {
  local bill id ref path actual
  if [[ -z "$operator_token" ]]; then
    echo "读取照片及试算需要 OP01，请检查 CUBBY_DEV_OPER_PASSWORD。" >&2
    return 1
  fi
  for bill in VIRTJD0002 VIRTYD0005 VIRTSF0008 VIRTZT0009 VIRTSF0014; do
    id="virt_p${bill: -2}"
    path="exceptions/photos"
    case "$id" in
      virt_p02|virt_p05)
        path="inbound-photos"
        ref="$(operator_api "parcels?waybillKeyword=$bill" |
          jq -er --arg id "$id" '.items[] | select(.parcelId==$id) | .photoRefs[0]')"
        ;;
      virt_p08|virt_p09)
        ref="$(operator_api "parcels/$id/pickup" | jq -er '.photoRef')"
        ;;
      virt_p14)
        ref="$(operator_api "parcels/$id/exceptions" |
          jq -er '.events[] | select(.userId=="virt_u4" and .action=="REPORT") | .evidenceRefs[0]')"
        ;;
    esac
    actual="$(operator_api "parcels/$id/$path/$ref" | base64 | tr -d '\n')"
    if [[ "$actual" != "$PNG_B64" ]]; then
      echo "$bill 照片内容不符。" >&2
      return 1
    fi
  done
  operator_api send-orders/quote -H 'Content-Type: application/json' \
    -d '{"carrierName":"顺丰速运","region":"浙江省","itemType":"文件","estimatedWeight":"1.001"}' |
    jq -e 'select((.tariffId | type)=="number" and .tariffId > 0 and .estimatedFee=="14.00")'
  echo "5 张虚拟照片及顺丰浙江文件试算通过。"
}

print_summary() {
  cat <<'EOF'

============================================================
  Cubby 虚拟驿站已就绪（本地开发演示环境）
============================================================
  工作人员 Web:  http://localhost:8081/login
  工作人员账号:  OP01（值班员） / OP02（林悦），口令见 deploy/.env
  模拟学生手机:  13800001001 林知夏 | 13800001002 周景行
                 13800001003 许清然 | 13800001004 陆明川

  可直接演示的代表数据:
  1. 到件入库（待上架确认）: 01-1-0001（完好）、01-2-0002（破损含图）
  2. 取件出库（在架待取）:   01-1-0003、02-1-0004、02-2-0005（破损含图）
  3. 滞留与超期:             04-1-0011（临期）、04-2-0012（超期在架）、04-3-0013（超期区）
  4. 寄件办理与揽收:         JS99000001（待到站核价）、JS99000002（待支付）、JS99000003（待揽收打面单）
  5. 异常件调查处理:         05-1-0014（待调查破损）、05-2-0015（处理中去向不明）
  6. 拒收退件管理:           05-3-0016（学生拒收待交接）、05-4-0017（已超期退回）
  7. 货架库位与资费:         01-05 号架各 1-4 层（20 库位）+ 6 条启用资费

  验证照片报价: ./scripts/virtual-station.sh --verify
  清理虚拟数据: ./scripts/virtual-station.sh --clean
  导出导入 CSV: ./scripts/virtual-station.sh --export-csv
============================================================
EOF
}

if [[ "$MODE" != shelves ]] && ! command -v jq >/dev/null; then
  echo "处理虚拟照片需要 jq，请先安装 jq。" >&2
  exit 1
fi

ensure_services

case "$MODE" in
  verify)
    trap 'finish_photos ""' EXIT
    login_station
    verify_station
    ;;
  clean)
    old_refs="$(previous_pickups)"
    clean_virtual_data
    remove_pickup_photos "$old_refs"
    station_photos clean
    echo "已清理虚拟驿站模拟数据并重算库位存量。"
    ;;
  shelves)
    seed_shelves
    echo "已初始化货架库位（货架: $SHELVES，每架 $LAYERS 层）。"
    ;;
  seed)
    trap 'finish_photos "$staged" "$photo08" "$photo09"' EXIT
    login_station
    old_refs="$(previous_pickups)"
    seed_shelves
    staged="$(stage_pickups)" || exit 1
    photo08="$(upload_pickup virt_p08 "${device_token:-$operator_token}")" || exit 1
    photo09="$(upload_pickup virt_p09 "${operator_token:-$device_token}")" || exit 1
    [[ -n "$photo08" && -n "$photo09" ]] || exit 1
    station_photos seed
    seed_virtual_station
    trap - EXIT
    finish_photos "" "$old_refs"
    print_summary
    ;;
esac
