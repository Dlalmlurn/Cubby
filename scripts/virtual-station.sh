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
  所有模拟业务数据使用 virt_ / VIRT / JS9900 前缀，重复运行幂等，不影响手工数据。

选项:
  --up                 先执行 docker compose up -d 并等待后端健康检查就绪
  --shelves-only       仅初始化货架库位（默认 01-05 号架各 1-4 层），不灌业务数据
  --export-csv [路径]  导出符合 G03 批量导入格式的 CSV（默认 ./shelves-demo.csv）
  --clean              仅清理虚拟驿站模拟数据并重算库位存量，保留手工数据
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
    --clean)
      MODE="clean"
      shift
      ;;
    --shelves)
      SHELVES="$2"
      shift 2
      ;;
    --layers)
      LAYERS="$2"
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

if [[ "$MODE" == "csv" ]]; then
  {
    printf '货架号,层号\n'
    for shelf in $SHELVES; do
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
    if curl --noproxy '*' -fsS "$HEALTH_URL" >/dev/null 2>&1; then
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
  for shelf in $SHELVES; do
    for ((layer = 1; layer <= LAYERS; layer++)); do
      if [[ $first -eq 0 ]]; then sql+=","; fi
      sql+="('${shelf//\'/\'\'}',${layer})"
      first=0
    done
  done
  sql+=" ON CONFLICT (shelf_no, layer_no) DO NOTHING;"
  psql_exec -q -c "$sql"
}

seed_photos() {
  # 64x64 暖橙色纯色有效 PNG（供入库破损件与出库照片预览使用，满足 Java ImageIO 校验）
  local png_b64="iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAIAAAAlC+aJAAAAWklEQVR42u3PQQ0AAAjDMO5fNCCx4K1B05m6Z9o1sVgsFovFYrFYLBaLxWKxWCwWi8VisVgsFovFYrFYLBaLxWKxWCwWi8VisVgsFovFYrFYLBaLxWKxWCwW2x828gJ3sW+PpwAAAABJRU5ErkJggg=="
  compose exec -T server sh -eu -c '
    dir="${CUBBY_PHOTO_DIRECTORY:-/app/photos}"
    mkdir -p "$dir"
    for n in 1 2 3 4; do
      target="$dir/11111111-1111-4111-8111-00000000000${n}.png"
      printf "%s" "$1" | base64 -d > "$target"
    done
  ' sh "$png_b64"
}

clean_virtual_data() {
  psql_exec -q <<'SQL'
BEGIN;
DELETE FROM notice_message WHERE event_key LIKE 'virt:%';
DELETE FROM exception_event WHERE parcel_id LIKE 'virt_%';
DELETE FROM refusal_request WHERE parcel_id LIKE 'virt_%';
DELETE FROM retention_sms WHERE parcel_id LIKE 'virt_%';
DELETE FROM pickup_record WHERE parcel_id LIKE 'virt_%';
DELETE FROM inbound_photo WHERE parcel_id LIKE 'virt_%';
DELETE FROM send_order WHERE order_id LIKE 'virt_%';
DELETE FROM parcel WHERE parcel_id LIKE 'virt_%';
DELETE FROM auth_session WHERE user_id LIKE 'virt_%' OR oper_id = 'OP02';
DELETE FROM verification_code WHERE original_user_id LIKE 'virt_%';
DELETE FROM user_account WHERE user_id LIKE 'virt_%';
UPDATE shelf_location s
SET stored_count = (
  SELECT count(*) FROM parcel p
  WHERE p.shelf_no = s.shelf_no AND p.layer_no = s.layer_no AND p.is_occupying
);
COMMIT;
SQL
}

seed_virtual_station() {
  psql_exec -q <<'SQL'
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

-- 3. 常用资费标准（按承运商 + 适用条件去重，避免重复写入）
INSERT INTO tariff_standard(carrier_name, apply_condition, billing_rule, is_enabled)
SELECT v.carrier_name, v.apply_condition, v.billing_rule, TRUE
FROM (VALUES
  ('顺丰速运', '{"region":"浙江省","itemType":"全部"}', '{"mode":"STEP","firstKg":"1.000","firstPrice":"12.00","stepKg":"1.000","stepPrice":"2.00"}'),
  ('顺丰速运', '{"region":"全部","itemType":"文件"}',   '{"mode":"FIXED","price":"15.00"}'),
  ('中通快递', '{"region":"浙江省","itemType":"全部"}', '{"mode":"STEP","firstKg":"1.000","firstPrice":"8.00","stepKg":"1.000","stepPrice":"1.50"}'),
  ('圆通速递', '{"region":"上海市","itemType":"全部"}', '{"mode":"STEP","firstKg":"1.000","firstPrice":"9.00","stepKg":"1.000","stepPrice":"2.00"}'),
  ('京东物流', '{"region":"全部","itemType":"全部"}',   '{"mode":"STEP","firstKg":"1.000","firstPrice":"10.00","stepKg":"1.000","stepPrice":"2.50"}'),
  ('EMS',      '{"region":"全部","itemType":"文件"}',   '{"mode":"FIXED","price":"12.00"}')
) AS v(carrier_name, apply_condition, billing_rule)
WHERE NOT EXISTS (
  SELECT 1 FROM tariff_standard t
  WHERE t.carrier_name = v.carrier_name
    AND t.is_enabled
    AND (
      (pg_input_is_valid(t.apply_condition, 'jsonb') AND t.apply_condition::jsonb = v.apply_condition::jsonb)
      OR t.apply_condition = v.apply_condition
    )
);

-- 4. 清理旧的虚拟业务记录后重建，保证时间基准始终贴合当前时刻
DELETE FROM notice_message WHERE event_key LIKE 'virt:%';
DELETE FROM exception_event WHERE parcel_id LIKE 'virt_%';
DELETE FROM refusal_request WHERE parcel_id LIKE 'virt_%';
DELETE FROM retention_sms WHERE parcel_id LIKE 'virt_%';
DELETE FROM pickup_record WHERE parcel_id LIKE 'virt_%';
DELETE FROM inbound_photo WHERE parcel_id LIKE 'virt_%';
DELETE FROM send_order WHERE order_id LIKE 'virt_%';
DELETE FROM parcel WHERE parcel_id LIKE 'virt_%';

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
  ('virt_p08', 'virt_u1', 0, '11111111-1111-4111-8111-000000000003.png', 0, LOCALTIMESTAMP(0) - INTERVAL '90 minutes', NULL),
  ('virt_p09', 'virt_u2', 1, '11111111-1111-4111-8111-000000000004.png', 1, LOCALTIMESTAMP(0) - INTERVAL '65 minutes', 'OP01'),
  ('virt_p10', NULL,      3, NULL,                                       NULL, LOCALTIMESTAMP(0) - INTERVAL '40 minutes', 'OP02');

-- 8. 滞留短信、异常事件与拒收申请
INSERT INTO retention_sms(parcel_id, first_attempt_time, sent_time) VALUES
  ('virt_p11', LOCALTIMESTAMP(0) - INTERVAL '11 hours', LOCALTIMESTAMP(0) - INTERVAL '11 hours');

INSERT INTO exception_event(
  parcel_id, event_time, source, action, user_id, oper_id,
  last_event_id, previous_type, exception_type, text, evidence_refs, pending, handling, responsible_party
) VALUES
  ('virt_p14', LOCALTIMESTAMP(0) - INTERVAL '3 hours', 'USER', 'REPORT', 'virt_u4', NULL,
   NULL, NULL, 2, '包裹外箱边角压损，希望核对入库照片。', ARRAY['11111111-1111-4111-8111-000000000001.png'], 'NONE', NULL, NULL);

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

  清理虚拟数据: ./scripts/virtual-station.sh --clean
  导出导入 CSV: ./scripts/virtual-station.sh --export-csv
============================================================
EOF
}

ensure_services

case "$MODE" in
  clean)
    clean_virtual_data
    echo "已清理虚拟驿站模拟数据并重算库位存量。"
    ;;
  shelves)
    seed_shelves
    echo "已初始化货架库位（货架: $SHELVES，每架 $LAYERS 层）。"
    ;;
  seed)
    seed_shelves
    seed_photos
    seed_virtual_station
    print_summary
    ;;
esac
