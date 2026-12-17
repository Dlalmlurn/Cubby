/* ==========================================================================
   杭电云驿 · 校园快递驿站管理系统
   Domain Data Store & PostgreSQL 8-Table Transaction Engine (Group 7 Schema)
   ========================================================================== */

(() => {
  'use strict';

  const HduApp = (window.HduApp = window.HduApp || {});

  // ------------------------------------------------------------------------
  // 1. Constants & Domain Enums (Aligned with 第7组.数据库表结构.xlsx)
  // ------------------------------------------------------------------------

  const CARRIER_ICONS = {
    '顺丰速运': 'assets/carriers/sf.png',
    '中通快递': 'assets/carriers/zto.png',
    '圆通速递': 'assets/carriers/yto.png',
    '京东物流': 'assets/carriers/jd.png',
    '韵达快递': 'assets/carriers/yunda.png',
    '邮政EMS': 'assets/carriers/ems.png',
    '极兔速递': 'assets/carriers/jt.png'
  };

  const CARRIER_NAMES = Object.keys(CARRIER_ICONS);

  const ZONE_META = {
    S: {
      code: 'S',
      label: 'S区',
      title: '小件标准架',
      size: '小件',
      capacityPerLayer: 15
    },
    M: {
      code: 'M',
      label: 'M区',
      title: '中件标准架',
      size: '中件',
      capacityPerLayer: 12
    },
    L: {
      code: 'L',
      label: 'L区',
      title: '大件重型架',
      size: '大件',
      capacityPerLayer: 8
    }
  };

  const SIZE_TO_ZONE = {
    '小件': 'S',
    '中件': 'M',
    '大件': 'L'
  };

  const ZONE_TO_SIZE = {
    S: '小件',
    M: '中件',
    L: '大件'
  };

  const PARCEL_STATUS_LABEL = {
    0: '在库待取',
    2: '已出库',
    3: '已退回'
  };

  const PACKAGING_STATUS_LABEL = {
    0: '完好',
    1: '外包装破损'
  };

  const PICKUP_METHOD_LABEL = {
    0: '自助机扫码',
    3: '后台补登'
  };

  const PICKER_RELATION_LABEL = {
    0: '本人',
    1: '非本人'
  };

  const EXCEPTION_TYPE_LABEL = {
    0: '丢失',
    1: '错拿',
    2: '破损',
    3: '去向无法确认'
  };

  const EXCEPTION_STATUS_LABEL = {
    0: '待调查',
    1: '处理中',
    2: '已找回',
    3: '已结案'
  };

  const ORDER_STATUS_LABEL = {
    0: '待寄出',
    1: '已支付',
    2: '已揽收',
    3: '已取消',
    4: '已拒收'
  };

  const CANCEL_REASON_LABEL = {
    0: '用户主动取消',
    1: '超时未到站'
  };

  // ------------------------------------------------------------------------
  // 2. Formatting & General Utilities
  // ------------------------------------------------------------------------

  function escapeHtml(str) {
    return String(str ?? '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  function pad2(n) {
    return String(n).padStart(2, '0');
  }

  function formatTimestamp(dateInput = new Date()) {
    const d = dateInput instanceof Date ? dateInput : new Date(dateInput);
    return (
      `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())} ` +
      `${pad2(d.getHours())}:${pad2(d.getMinutes())}:${pad2(d.getSeconds())}`
    );
  }

  function formatShortTime(dateInput = new Date()) {
    const d = dateInput instanceof Date ? dateInput : new Date(dateInput);
    return (
      `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())} ` +
      `${pad2(d.getHours())}:${pad2(d.getMinutes())}`
    );
  }

  function offsetHours(hoursDelta) {
    return formatTimestamp(new Date(Date.now() + hoursDelta * 3600 * 1000));
  }

  function parseTs(tsStr) {
    if (!tsStr) return null;
    return new Date(String(tsStr).replace(' ', 'T'));
  }

  function maskMobile(mobile) {
    if (!mobile || mobile.length !== 11) return '收件人 ****';
    return `${mobile.slice(0, 3)}****${mobile.slice(7)}`;
  }

  function renderCarrierHtml(carrierName, fallbackText = '待选快递公司') {
    if (!carrierName) {
      return `<span class="carrier-placeholder">${escapeHtml(fallbackText)}</span>`;
    }
    const iconPath = CARRIER_ICONS[carrierName];
    if (!iconPath) {
      return `<span>${escapeHtml(carrierName)}</span>`;
    }
    return `<span class="carrier-inline"><img class="carrier-icon" src="${escapeHtml(iconPath)}" alt="" width="18" height="18" /><span>${escapeHtml(carrierName)}</span></span>`;
  }

  function renderBarcodeSvg(svgEl, codeText) {
    if (!svgEl) return;
    const width = 260;
    const height = 28;
    const seedStr = codeText || 'S02-2-0483';
    let x = 2;
    const rects = [];

    rects.push(`<rect x="${x}" y="0" width="2.5" height="${height}" fill="#181C20"/>`);
    x += 4.5;
    rects.push(`<rect x="${x}" y="0" width="1.5" height="${height}" fill="#181C20"/>`);
    x += 4;

    for (let i = 0; i < seedStr.length; i += 1) {
      const code = seedStr.charCodeAt(i);
      for (let bit = 0; bit < 4; bit += 1) {
        const w = (code >> bit) & 1 ? 3.2 : 1.4;
        const gap = (code >> ((bit + 2) % 5)) & 1 ? 2.6 : 1.4;
        if (x + w > width - 12) break;
        rects.push(`<rect x="${x.toFixed(1)}" y="0" width="${w.toFixed(1)}" height="${height}" fill="#181C20"/>`);
        x += w + gap;
      }
    }

    let idx = 0;
    while (x < width - 11) {
      const w = idx % 3 === 0 ? 2.6 : 1.3;
      const gap = idx % 2 === 0 ? 2.2 : 1.5;
      rects.push(`<rect x="${x.toFixed(1)}" y="0" width="${w.toFixed(1)}" height="${height}" fill="#181C20"/>`);
      x += w + gap;
      idx += 1;
    }

    rects.push(`<rect x="${width - 8}" y="0" width="1.5" height="${height}" fill="#181C20"/>`);
    rects.push(`<rect x="${width - 4.5}" y="0" width="2.5" height="${height}" fill="#181C20"/>`);

    svgEl.innerHTML = rects.join('');
  }

  // ------------------------------------------------------------------------
  // 3. Seed Data (8 PostgreSQL Tables)
  // ------------------------------------------------------------------------

  // Table: operator (第7组工作人员)
  const operators = [
    { operId: 'OP01', operName: '姜晨', role: '驿站操作员' },
    { operId: 'OP02', operName: '吕展颜', role: '驿站操作员' },
    { operId: 'OP03', operName: '李梓柯', role: '驿站操作员' },
    { operId: 'OP04', operName: '陈盛漳', role: '驿站操作员' },
    { operId: 'OP05', operName: '夏俊杰', role: '驿站操作员' }
  ];

  // Table: user_account (D4)
  const userAccounts = [
    { userId: 'USR8F1A01', userName: '周明远', mobile: '13858194021', createdAt: offsetHours(-720) },
    { userId: 'USR8F1A02', userName: '林若溪', mobile: '15967123845', createdAt: offsetHours(-640) },
    { userId: 'USR8F1A03', userName: '王宇航', mobile: '18757109283', createdAt: offsetHours(-510) },
    { userId: 'USR8F1A05', userName: '张思琪', mobile: '13957126304', createdAt: offsetHours(-360) },
    { userId: 'USR8F1A06', userName: '陈志豪', mobile: '15088653219', createdAt: offsetHours(-290) },
    { userId: 'USR8F1A07', userName: '吴欣怡', mobile: '13588472910', createdAt: offsetHours(-240) },
    { userId: 'USR8F1A08', userName: '赵子墨', mobile: '18868123409', createdAt: offsetHours(-180) },
    { userId: 'USR8F1A09', userName: '郑可欣', mobile: '13757198234', createdAt: offsetHours(-120) }
  ];

  // Table: shelf_location (D2) — S / M / L Zones
  const INITIAL_SHELF_LAYOUT = {
    S: {
      shelves: ['S01', 'S02', 'S03', 'S04'],
      counts: {
        'S01-4': 6,  'S01-3': 11, 'S01-2': 13, 'S01-1': 9,
        'S02-4': 8,  'S02-3': 14, 'S02-2': 11, 'S02-1': 7,
        'S03-4': 5,  'S03-3': 9,  'S03-2': 12, 'S03-1': 10,
        'S04-4': 4,  'S04-3': 7,  'S04-2': 9,  'S04-1': 6
      }
    },
    M: {
      shelves: ['M01', 'M02', 'M03'],
      counts: {
        'M01-4': 5,  'M01-3': 9,  'M01-2': 11, 'M01-1': 8,
        'M02-4': 6,  'M02-3': 8,  'M02-2': 10, 'M02-1': 7,
        'M03-4': 4,  'M03-3': 6,  'M03-2': 9,  'M03-1': 5
      }
    },
    L: {
      shelves: ['L01', 'L02'],
      counts: {
        'L01-4': 3,  'L01-3': 6,  'L01-2': 7,  'L01-1': 5,
        'L02-4': 2,  'L02-3': 4,  'L02-2': 6,  'L02-1': 4
      }
    }
  };

  const shelfLocations = [];
  Object.entries(INITIAL_SHELF_LAYOUT).forEach(([zone, cfg]) => {
    const meta = ZONE_META[zone];
    cfg.shelves.forEach((shelfNo) => {
      for (let layerNo = 4; layerNo >= 1; layerNo -= 1) {
        shelfLocations.push({
          shelfNo,
          layerNo,
          storedCount: cfg.counts[`${shelfNo}-${layerNo}`] ?? 0,
          sizeCategory: meta.size,
          capacityHint: meta.capacityPerLayer
        });
      }
    });
  });

  // Table: tariff_standard (D5)
  const tariffStandards = [
    {
      tariffId: 101,
      carrierName: '顺丰速运',
      applyCondition: '江浙沪皖省内及周边普快件（<= 20 kg）',
      billingRule: '首重 1kg 12.00 元，续重 2.00 元/kg',
      baseFee: 12,
      stepFee: 2,
      isEnabled: true
    },
    {
      tariffId: 102,
      carrierName: '顺丰速运',
      applyCondition: '跨省特快专递 / 毕业季行李特惠',
      billingRule: '首重 1kg 18.00 元，续重 6.00 元/kg',
      baseFee: 18,
      stepFee: 6,
      isEnabled: true
    },
    {
      tariffId: 103,
      carrierName: '中通快递',
      applyCondition: '校园普惠寄件 · 全国大陆非偏远地区',
      billingRule: '首重 1kg 8.00 元，续重 3.00 元/kg',
      baseFee: 8,
      stepFee: 3,
      isEnabled: true
    },
    {
      tariffId: 104,
      carrierName: '圆通速递',
      applyCondition: '全国大陆标准快递（含校内学生补贴）',
      billingRule: '首重 1kg 7.50 元，续重 2.50 元/kg',
      baseFee: 7.5,
      stepFee: 2.5,
      isEnabled: true
    },
    {
      tariffId: 105,
      carrierName: '京东物流',
      applyCondition: '杭州同城及长三角当日达 / 次日达',
      billingRule: '首重 1kg 11.00 元，续重 3.00 元/kg',
      baseFee: 11,
      stepFee: 3,
      isEnabled: true
    },
    {
      tariffId: 106,
      carrierName: '韵达快递',
      applyCondition: '国内普通包裹（含偏远地区中转加收外）',
      billingRule: '首重 1kg 8.00 元，续重 3.50 元/kg',
      baseFee: 8,
      stepFee: 3.5,
      isEnabled: true
    },
    {
      tariffId: 107,
      carrierName: '邮政EMS',
      applyCondition: '档案袋 / 毕业生户口档案及偏远可达件',
      billingRule: '首重 1kg 14.00 元，续重 4.00 元/kg',
      baseFee: 14,
      stepFee: 4,
      isEnabled: true
    },
    {
      tariffId: 108,
      carrierName: '极兔速递',
      applyCondition: '江浙沪寄递优惠档（单件 <= 5 kg）',
      billingRule: '首重 1kg 6.50 元，续重 2.00 元/kg',
      baseFee: 6.5,
      stepFee: 2,
      isEnabled: true
    },
    {
      tariffId: 109,
      carrierName: '中通快递',
      applyCondition: '2026 春季旧版阶梯资费（历史已引用保留）',
      billingRule: '首重 1kg 9.00 元，续重 3.50 元/kg',
      baseFee: 9,
      stepFee: 3.5,
      isEnabled: false
    }
  ];

  // Table: parcel (D1) & inbound_photo
  const parcels = [
    {
      parcelId: 'PRC2026112600482',
      carrierName: '顺丰速运',
      waybillNo: 'SF1684920384712',
      recipientMobile: '13858194021',
      recipientId: 'USR8F1A01',
      shelfNo: 'S02',
      layerNo: 2,
      pickupSuffix: '0482',
      pickupCode: 'S02-2-0482',
      sizeCategory: '小件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 72,
      inboundTime: offsetHours(-3),
      remindTime: offsetHours(45),
      expireTime: offsetHours(69),
      shelvedTime: offsetHours(-2.9),
      isOccupying: true,
      remindedAt: null,
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '姜晨'
    },
    {
      parcelId: 'PRC2026112600481',
      carrierName: '中通快递',
      waybillNo: 'ZT7832940182734',
      recipientMobile: '15967123845',
      recipientId: 'USR8F1A02',
      shelfNo: 'M01',
      layerNo: 2,
      pickupSuffix: '0481',
      pickupCode: 'M01-2-0481',
      sizeCategory: '中件',
      packagingStatus: 1,
      parcelStatus: 0,
      keepHours: 72,
      inboundTime: offsetHours(-5),
      remindTime: offsetHours(43),
      expireTime: offsetHours(67),
      shelvedTime: offsetHours(-4.8),
      isOccupying: true,
      remindedAt: null,
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: 2,
      exceptionStatus: 1,
      exceptionRecord: `[${offsetHours(-4.6)}] 姜晨：入库检查发现边角压损，已拍摄台面存证照片并上架待收件人核验。`,
      responsibleParty: '中通快递分拨运输环节（初步记录）',
      operatorName: '姜晨'
    },
    {
      parcelId: 'PRC2026112600480',
      carrierName: '京东物流',
      waybillNo: 'JDVA29384710293',
      recipientMobile: '18757109283',
      recipientId: 'USR8F1A03',
      shelfNo: 'L01',
      layerNo: 2,
      pickupSuffix: '0480',
      pickupCode: 'L01-2-0480',
      sizeCategory: '大件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 168,
      inboundTime: offsetHours(-2),
      remindTime: offsetHours(118),
      expireTime: offsetHours(166),
      shelvedTime: offsetHours(-1.9),
      isOccupying: true,
      remindedAt: null,
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '姜晨'
    },
    {
      parcelId: 'PRC2026112600479',
      carrierName: '圆通速递',
      waybillNo: 'YT9847123098412',
      recipientMobile: '13396501827',
      recipientId: null, // Unlinked mobile for Exception/Special parcel module
      shelfNo: 'S03',
      layerNo: 3,
      pickupSuffix: '0479',
      pickupCode: 'S03-3-0479',
      sizeCategory: '小件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 168,
      inboundTime: offsetHours(-8),
      remindTime: offsetHours(112),
      expireTime: offsetHours(160),
      shelvedTime: offsetHours(-7.9),
      isOccupying: true,
      remindedAt: null,
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '吕展颜'
    },
    {
      parcelId: 'PRC2026112400462',
      carrierName: '韵达快递',
      waybillNo: 'YD4329817465091',
      recipientMobile: '13957126304',
      recipientId: 'USR8F1A05',
      shelfNo: 'M02',
      layerNo: 3,
      pickupSuffix: '0462',
      pickupCode: 'M02-3-0462',
      sizeCategory: '中件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 168,
      inboundTime: offsetHours(-126),
      remindTime: offsetHours(-6),
      expireTime: offsetHours(42),
      shelvedTime: offsetHours(-125.8),
      isOccupying: true,
      remindedAt: null, // Reached 5-day remindTime, due to send retention SMS!
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '吕展颜'
    },
    {
      parcelId: 'PRC2026112400459',
      carrierName: '邮政EMS',
      waybillNo: 'EM1192837465012',
      recipientMobile: '15088653219',
      recipientId: 'USR8F1A06',
      shelfNo: 'S01',
      layerNo: 4,
      pickupSuffix: '0459',
      pickupCode: 'S01-4-0459',
      sizeCategory: '小件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 168,
      inboundTime: offsetHours(-130),
      remindTime: offsetHours(-10),
      expireTime: offsetHours(38),
      shelvedTime: offsetHours(-129.7),
      isOccupying: true,
      remindedAt: null, // Due to send retention SMS
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '陈盛漳'
    },
    {
      parcelId: 'PRC2026112400455',
      carrierName: '极兔速递',
      waybillNo: 'JT5298374109283',
      recipientMobile: '13588472910',
      recipientId: 'USR8F1A07',
      shelfNo: 'S04',
      layerNo: 2,
      pickupSuffix: '0455',
      pickupCode: 'S04-2-0455',
      sizeCategory: '小件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 168,
      inboundTime: offsetHours(-142),
      remindTime: offsetHours(-22),
      expireTime: offsetHours(26),
      shelvedTime: offsetHours(-141.5),
      isOccupying: true,
      remindedAt: offsetHours(-21.5), // Already reminded
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '陈盛漳'
    },
    {
      parcelId: 'PRC2026112300441',
      carrierName: '顺丰速运',
      waybillNo: 'SF1684920389901',
      recipientMobile: '13858194021',
      recipientId: 'USR8F1A01',
      shelfNo: 'S02',
      layerNo: 3,
      pickupSuffix: '0441',
      pickupCode: 'S02-3-0441',
      sizeCategory: '小件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 168,
      inboundTime: offsetHours(-176),
      remindTime: offsetHours(-56),
      expireTime: offsetHours(-8), // Expired (> 7 days), still occupying S02-3!
      shelvedTime: offsetHours(-175.5),
      isOccupying: true,
      remindedAt: offsetHours(-55.8),
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '夏俊杰'
    },
    {
      parcelId: 'PRC2026112300438',
      carrierName: '中通快递',
      waybillNo: 'ZT7832940178921',
      recipientMobile: '13757198234',
      recipientId: 'USR8F1A09',
      shelfNo: 'M01',
      layerNo: 4,
      pickupSuffix: '0438',
      pickupCode: 'M01-4-0438',
      sizeCategory: '中件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 168,
      inboundTime: offsetHours(-173),
      remindTime: offsetHours(-53),
      expireTime: offsetHours(-5), // Expired (> 7 days), still occupying M01-4!
      shelvedTime: offsetHours(-172.8),
      isOccupying: true,
      remindedAt: offsetHours(-52.6),
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '夏俊杰'
    },
    {
      parcelId: 'PRC2026112200412',
      carrierName: '圆通速递',
      waybillNo: 'YT9847123087109',
      recipientMobile: '15858102938',
      recipientId: 'USR8F1A10',
      shelfNo: 'L02',
      layerNo: 1,
      pickupSuffix: '0412',
      pickupCode: 'L02-1-0412',
      sizeCategory: '大件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 168,
      inboundTime: offsetHours(-200),
      remindTime: offsetHours(-80),
      expireTime: offsetHours(-32),
      shelvedTime: offsetHours(-199.5),
      isOccupying: false, // Already moved to overdue pile!
      remindedAt: offsetHours(-79.8),
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '李梓柯'
    },
    {
      parcelId: 'PRC2026112200405',
      carrierName: '中通快递',
      waybillNo: 'ZT7832940169001',
      recipientMobile: '15967123845',
      recipientId: 'USR8F1A02',
      shelfNo: 'M03',
      layerNo: 2,
      pickupSuffix: '0405',
      pickupCode: 'M03-2-0405',
      sizeCategory: '中件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 168,
      inboundTime: offsetHours(-192),
      remindTime: offsetHours(-72),
      expireTime: offsetHours(-24),
      shelvedTime: offsetHours(-191.6),
      isOccupying: false, // In overdue pile!
      remindedAt: offsetHours(-71.9),
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '姜晨'
    },
    {
      parcelId: 'PRC2026112500468',
      carrierName: '韵达快递',
      waybillNo: 'YD4329817452019',
      recipientMobile: '18268091247',
      recipientId: null, // Unlinked mobile
      shelfNo: 'M02',
      layerNo: 2,
      pickupSuffix: '0468',
      pickupCode: 'M02-2-0468',
      sizeCategory: '中件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 72,
      inboundTime: offsetHours(-19),
      remindTime: offsetHours(29),
      expireTime: offsetHours(53),
      shelvedTime: offsetHours(-18.7),
      isOccupying: true,
      remindedAt: null,
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: 0, // 丢失
      exceptionStatus: 0, // 待调查
      exceptionRecord: `[${offsetHours(-2.1)}] 吕展颜：收件人反馈到 M02-2 货架未找到包裹，登记待查。`,
      responsibleParty: null,
      operatorName: '吕展颜'
    },
    {
      parcelId: 'PRC2026112500466',
      carrierName: '极兔速递',
      waybillNo: 'JT5298374094401',
      recipientMobile: '13588472910',
      recipientId: 'USR8F1A07',
      shelfNo: 'S01',
      layerNo: 2,
      pickupSuffix: '0466',
      pickupCode: 'S01-2-0466',
      sizeCategory: '小件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 72,
      inboundTime: offsetHours(-26),
      remindTime: offsetHours(22),
      expireTime: offsetHours(46),
      shelvedTime: offsetHours(-25.8),
      isOccupying: true,
      remindedAt: null,
      refusalRequestedAt: offsetHours(-3.5), // Pending refusal handover!
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '陈盛漳'
    },
    {
      parcelId: 'PRC2026112500463',
      carrierName: '圆通速递',
      waybillNo: 'YT9847123082209',
      recipientMobile: '13605718492',
      recipientId: 'USR8F1A04',
      shelfNo: 'M01',
      layerNo: 3,
      pickupSuffix: '0463',
      pickupCode: 'M01-3-0463',
      sizeCategory: '中件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 72,
      inboundTime: offsetHours(-30),
      remindTime: offsetHours(18),
      expireTime: offsetHours(42),
      shelvedTime: offsetHours(-29.7),
      isOccupying: true,
      remindedAt: null,
      refusalRequestedAt: offsetHours(-6.2), // Pending refusal handover!
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '李梓柯'
    },
    {
      parcelId: 'PRC2026112200399',
      carrierName: '极兔速递',
      waybillNo: 'JT5298374088022',
      recipientMobile: '15088653219',
      recipientId: 'USR8F1A06',
      shelfNo: 'S03',
      layerNo: 2,
      pickupSuffix: '0399',
      pickupCode: 'S03-2-0399',
      sizeCategory: '小件',
      packagingStatus: 0,
      parcelStatus: 0,
      keepHours: 168,
      inboundTime: offsetHours(-188),
      remindTime: offsetHours(-68),
      expireTime: offsetHours(-20),
      shelvedTime: offsetHours(-187.5),
      isOccupying: false, // Overdue pile + user also requested refusal!
      remindedAt: offsetHours(-67.9),
      refusalRequestedAt: offsetHours(-1.5),
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '夏俊杰'
    },
    {
      parcelId: 'PRC2026112500475',
      carrierName: '顺丰速运',
      waybillNo: 'SF1684920381104',
      recipientMobile: '18868123409',
      recipientId: 'USR8F1A08',
      shelfNo: 'M03',
      layerNo: 1,
      pickupSuffix: '0475',
      pickupCode: 'M03-1-0475',
      sizeCategory: '中件',
      packagingStatus: 1,
      parcelStatus: 2, // 已出库
      keepHours: 72,
      inboundTime: offsetHours(-22),
      remindTime: offsetHours(26),
      expireTime: offsetHours(50),
      shelvedTime: offsetHours(-21.8),
      isOccupying: false,
      remindedAt: null,
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: 1, // 错拿
      exceptionStatus: 2, // 已找回
      exceptionRecord:
        `[${offsetHours(-14)}] 夏俊杰：同层取件人误取外包装相似件，暂挂错拿调查。\n` +
        `[${offsetHours(-10)}] 姜晨：已联系误取同学归还并于自助机复核出库，原包装与入库写真比对无新增损毁。`,
      responsibleParty: '现场取件人误取（已归还结清）',
      operatorName: '夏俊杰'
    },
    {
      parcelId: 'PRC2026112500472',
      carrierName: '京东物流',
      waybillNo: 'JDVA29384698120',
      recipientMobile: '13858194021',
      recipientId: 'USR8F1A01',
      shelfNo: 'S01',
      layerNo: 2,
      pickupSuffix: '0472',
      pickupCode: 'S01-2-0472',
      sizeCategory: '小件',
      packagingStatus: 0,
      parcelStatus: 2,
      keepHours: 72,
      inboundTime: offsetHours(-24),
      remindTime: offsetHours(24),
      expireTime: offsetHours(48),
      shelvedTime: offsetHours(-23.9),
      isOccupying: false,
      remindedAt: null,
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '李梓柯'
    },
    {
      parcelId: 'PRC2026112500470',
      carrierName: '极兔速递',
      waybillNo: 'JT5298374098112',
      recipientMobile: '15967123845',
      recipientId: 'USR8F1A02',
      shelfNo: 'S03',
      layerNo: 1,
      pickupSuffix: '0470',
      pickupCode: 'S03-1-0470',
      sizeCategory: '小件',
      packagingStatus: 0,
      parcelStatus: 2,
      keepHours: 72,
      inboundTime: offsetHours(-28),
      remindTime: offsetHours(20),
      expireTime: offsetHours(44),
      shelvedTime: offsetHours(-27.8),
      isOccupying: false,
      remindedAt: null,
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '姜晨'
    },
    {
      parcelId: 'PRC2026112500464',
      carrierName: '中通快递',
      waybillNo: 'ZT7832940165400',
      recipientMobile: '18757109283',
      recipientId: 'USR8F1A03',
      shelfNo: 'S04',
      layerNo: 3,
      pickupSuffix: '0464',
      pickupCode: 'S04-3-0464',
      sizeCategory: '小件',
      packagingStatus: 0,
      parcelStatus: 2,
      keepHours: 72,
      inboundTime: offsetHours(-32),
      remindTime: offsetHours(16),
      expireTime: offsetHours(40),
      shelvedTime: offsetHours(-31.7),
      isOccupying: false,
      remindedAt: null,
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: 3, // 去向无法确认
      exceptionStatus: 3, // 已结案
      exceptionRecord:
        `[${offsetHours(-18)}] 陈盛漳：盘点时发现 S04-3-0464 空位，调取监控与漏扫队列核实。\n` +
        `[${offsetHours(-15)}] 陈盛漳：收件人确认当日同寝代取漏扫，已补登出库并完成闭环。`,
      responsibleParty: '站内通道高峰期漏扫（已由操作员陈盛漳核实补登）',
      operatorName: '陈盛漳'
    },
    {
      parcelId: 'PRC2026112100319',
      carrierName: '圆通速递',
      waybillNo: 'YT9847122910455',
      recipientMobile: '13957126304',
      recipientId: 'USR8F1A05',
      shelfNo: 'L01',
      layerNo: 4,
      pickupSuffix: '0319',
      pickupCode: 'L01-4-0319',
      sizeCategory: '大件',
      packagingStatus: 0,
      parcelStatus: 3, // 已退回
      keepHours: 72,
      inboundTime: offsetHours(-120),
      remindTime: offsetHours(-72),
      expireTime: offsetHours(-48),
      shelvedTime: offsetHours(-119.5),
      isOccupying: false,
      remindedAt: offsetHours(-71.8),
      refusalRequestedAt: offsetHours(-50),
      returnReason: 1, // 拒收
      returnTime: offsetHours(-42),
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: '夏俊杰'
    }
  ];

  // Table: inbound_photo
  const inboundPhotos = [
    {
      photoId: 9001,
      parcelId: 'PRC2026112600481',
      photoRef: 'sample:inspection',
      photoTime: offsetHours(-5)
    },
    {
      photoId: 9002,
      parcelId: 'PRC2026112500475',
      photoRef: 'sample:inspection',
      photoTime: offsetHours(-22)
    }
  ];

  // Table: pickup_record (D3)
  const pickupRecords = [
    {
      pickupId: 3001,
      parcelId: 'PRC2026112500475',
      pickerId: 'USR8F1A08',
      pickerMobile: '18868123409',
      pickupMethod: 0, // 用户自助扫码
      photoRef: 'kiosk:cam-01:20261125-0475',
      pickerRelation: 0, // 本人
      registerTime: offsetHours(-9.5),
      operId: null,
      kioskCode: 'KIOSK-01'
    },
    {
      pickupId: 3002,
      parcelId: 'PRC2026112500472',
      pickerId: 'USR8F1A01',
      pickerMobile: '13858194021',
      pickupMethod: 0,
      photoRef: 'kiosk:cam-02:20261125-0472',
      pickerRelation: 0,
      registerTime: offsetHours(-11.2),
      operId: null,
      kioskCode: 'KIOSK-02'
    },
    {
      pickupId: 3003,
      parcelId: 'PRC2026112500470',
      pickerId: 'USR8F1A01',
      pickerMobile: '13858194021',
      pickupMethod: 0,
      photoRef: 'kiosk:cam-01:20261125-0470',
      pickerRelation: 1, // 非本人代取
      registerTime: offsetHours(-13.4),
      operId: null,
      kioskCode: 'KIOSK-01'
    },
    {
      pickupId: 3004,
      parcelId: 'PRC2026112500464',
      pickerId: null,
      pickerMobile: null,
      pickupMethod: 3, // 工作人员后台补登
      photoRef: null,
      pickerRelation: null,
      registerTime: offsetHours(-15),
      operId: 'OP04',
      kioskCode: null
    }
  ];

  // Table: send_order (D6)
  const sendOrders = [
    {
      orderId: 'SND202611260101',
      senderId: 'USR8F1A01',
      carrierName: '顺丰速运',
      tariffId: 101,
      itemType: '教材书籍与实验报告',
      senderName: '周明远',
      senderMobile: '13858194021',
      originAddress: '杭电下沙校区站',
      receiverName: '周志强',
      receiverMobile: '13910028374',
      receiverAddress: '江苏省南京市玄武区中山路 188 号',
      estimatedFee: 14.00,
      sendCode: 'JJ-849201',
      orderStatus: 0, // 待寄出（未到站）
      orderTime: offsetHours(-4),
      arrivalTime: null,
      identityResult: null,
      inspectionResult: null,
      actualWeight: null,
      actualFee: null,
      payTime: null,
      waybillNo: null,
      collectTime: null,
      arrivalLimitHours: 48,
      arrivalDeadline: offsetHours(44),
      cancelReason: null,
      latePayFlag: false
    },
    {
      orderId: 'SND202611260102',
      senderId: 'USR8F1A02',
      carrierName: '中通快递',
      tariffId: 103,
      itemType: '换季衣物两件',
      senderName: '林若溪',
      senderMobile: '15967123845',
      originAddress: '杭电下沙校区站',
      receiverName: '林雪梅',
      receiverMobile: '13755129034',
      receiverAddress: '浙江省宁波市鄞州区学府路 66 号',
      estimatedFee: 11.00,
      sendCode: 'JJ-849202',
      orderStatus: 0, // 待寄出（已到站并通过实名验视，已录重核费待支付）
      orderTime: offsetHours(-6),
      arrivalTime: offsetHours(-1.2),
      identityResult: 1,
      inspectionResult: 1,
      actualWeight: 1.850,
      actualFee: 11.00,
      payTime: null,
      waybillNo: null,
      collectTime: null,
      arrivalLimitHours: 48,
      arrivalDeadline: offsetHours(42),
      cancelReason: null,
      latePayFlag: false
    },
    {
      orderId: 'SND202611250098',
      senderId: 'USR8F1A03',
      carrierName: '圆通速递',
      tariffId: 104,
      itemType: '机械键盘（原盒包装）',
      senderName: '王宇航',
      senderMobile: '18757109283',
      originAddress: '杭电下沙校区站',
      receiverName: '张伟',
      receiverMobile: '13612349876',
      receiverAddress: '上海市杨浦区国定路 777 号',
      estimatedFee: 10.00,
      sendCode: 'JJ-849198',
      orderStatus: 1, // 已支付，待揽收
      orderTime: offsetHours(-16),
      arrivalTime: offsetHours(-4.5),
      identityResult: 1,
      inspectionResult: 1,
      actualWeight: 1.420,
      actualFee: 10.00,
      payTime: offsetHours(-4.2),
      waybillNo: 'YT9847123990101',
      collectTime: null,
      arrivalLimitHours: 48,
      arrivalDeadline: offsetHours(32),
      cancelReason: null,
      latePayFlag: false
    },
    {
      orderId: 'SND202611250095',
      senderId: 'USR8F1A06',
      carrierName: '京东物流',
      tariffId: 105,
      itemType: '示波器配件箱',
      senderName: '陈志豪',
      senderMobile: '15088653219',
      originAddress: '杭电下沙校区站',
      receiverName: '刘工',
      receiverMobile: '15821094832',
      receiverAddress: '浙江省嘉兴市南湖区科创中心 B 座 502',
      estimatedFee: 14.00,
      sendCode: 'JJ-849195',
      orderStatus: 1, // 已支付，待揽收
      orderTime: offsetHours(-19),
      arrivalTime: offsetHours(-5.8),
      identityResult: 1,
      inspectionResult: 1,
      actualWeight: 2.340,
      actualFee: 17.00,
      payTime: offsetHours(-5.6),
      waybillNo: 'JDVA29384880112',
      collectTime: null,
      arrivalLimitHours: 48,
      arrivalDeadline: offsetHours(29),
      cancelReason: null,
      latePayFlag: false
    },
    {
      orderId: 'SND202611240089',
      senderId: 'USR8F1A05',
      carrierName: '顺丰速运',
      tariffId: 102,
      itemType: '毕业论文装订材料',
      senderName: '张思琪',
      senderMobile: '13957126304',
      originAddress: '杭电下沙校区站',
      receiverName: '张教授',
      receiverMobile: '13801239988',
      receiverAddress: '北京市海淀区中关村大街 59 号',
      estimatedFee: 18.00,
      sendCode: 'JJ-849189',
      orderStatus: 2, // 已揽收
      orderTime: offsetHours(-36),
      arrivalTime: offsetHours(-26),
      identityResult: 1,
      inspectionResult: 1,
      actualWeight: 0.920,
      actualFee: 18.00,
      payTime: offsetHours(-25.8),
      waybillNo: 'SF1684920994012',
      collectTime: offsetHours(-20),
      arrivalLimitHours: 48,
      arrivalDeadline: offsetHours(12),
      cancelReason: null,
      latePayFlag: false
    },
    {
      orderId: 'SND202611240084',
      senderId: 'USR8F1A07',
      carrierName: '极兔速递',
      tariffId: 108,
      itemType: '宿舍收纳用品',
      senderName: '吴欣怡',
      senderMobile: '13588472910',
      originAddress: '杭电下沙校区站',
      receiverName: '吴静',
      receiverMobile: '13987654321',
      receiverAddress: '安徽省合肥市蜀山区长江西路 130 号',
      estimatedFee: 8.50,
      sendCode: 'JJ-849184',
      orderStatus: 0, // 已超过 arrivalDeadline 但仍未到站
      orderTime: offsetHours(-56),
      arrivalTime: null,
      identityResult: null,
      inspectionResult: null,
      actualWeight: null,
      actualFee: null,
      payTime: null,
      waybillNo: null,
      collectTime: null,
      arrivalLimitHours: 48,
      arrivalDeadline: offsetHours(-8),
      cancelReason: null,
      latePayFlag: false
    },
    {
      orderId: 'SND202611230076',
      senderId: 'USR8F1A09',
      carrierName: '邮政EMS',
      tariffId: 107,
      itemType: '三方协议与纸质资料',
      senderName: '郑可欣',
      senderMobile: '13757198234',
      originAddress: '杭电下沙校区站',
      receiverName: '陈人事',
      receiverMobile: '13510928374',
      receiverAddress: '广东省深圳市南山区高新南一道 9 号',
      estimatedFee: 14.00,
      sendCode: 'JJ-849176',
      orderStatus: 3, // 已取消
      orderTime: offsetHours(-78),
      arrivalTime: null,
      identityResult: null,
      inspectionResult: null,
      actualWeight: null,
      actualFee: null,
      payTime: null,
      waybillNo: null,
      collectTime: null,
      arrivalLimitHours: 48,
      arrivalDeadline: offsetHours(-30),
      cancelReason: 1,
      latePayFlag: true
    },
    {
      orderId: 'SND202611250091',
      senderId: 'USR8F1A08',
      carrierName: '韵达快递',
      tariffId: 106,
      itemType: '大容量充电宝 / 气雾罐',
      senderName: '赵子墨',
      senderMobile: '18868123409',
      originAddress: '杭电下沙校区站',
      receiverName: '赵亮',
      receiverMobile: '18612345678',
      receiverAddress: '四川省成都市武侯区一环路南一段 24 号',
      estimatedFee: 11.50,
      sendCode: 'JJ-849191',
      orderStatus: 4, // 已拒收
      orderTime: offsetHours(-29),
      arrivalTime: offsetHours(-23),
      identityResult: 1,
      inspectionResult: 0,
      actualWeight: null,
      actualFee: null,
      payTime: null,
      waybillNo: null,
      collectTime: null,
      arrivalLimitHours: 48,
      arrivalDeadline: offsetHours(19),
      cancelReason: null,
      latePayFlag: false
    }
  ];

  // ------------------------------------------------------------------------
  // 4. Store State & Transaction Methods
  // ------------------------------------------------------------------------

  const state = {
    currentRoute: 'inbound',
    currentOperatorId: 'OP01',
    nextSuffix: 483,
    nextTariffId: 110,
    nextPickupId: 3005,
    nextPhotoId: 9003,
    sampleImageAvailable: false
  };

  function getCurrentOperator() {
    return operators.find((o) => o.operId === state.currentOperatorId) || operators[0];
  }

  function setCurrentOperator(operId) {
    const found = operators.find((o) => o.operId === operId);
    if (!found) return false;
    state.currentOperatorId = found.operId;
    return true;
  }

  function addOperator(operName, role = '驿站操作员') {
    const name = String(operName || '').trim();
    if (!name) return { ok: false, message: '工作人员姓名不能为空' };
    const nextNum = operators.length + 1;
    const operId = `OP${String(nextNum).padStart(2, '0')}`;
    const item = { operId, operName: name, role };
    operators.push(item);
    return { ok: true, operator: item };
  }

  function findShelf(shelfNo, layerNo) {
    return shelfLocations.find((s) => s.shelfNo === shelfNo && s.layerNo === Number(layerNo)) || null;
  }

  function getZoneOfShelf(shelfNo) {
    const ch = String(shelfNo || '').charAt(0).toUpperCase();
    if (ZONE_META[ch]) return ch;
    const bay = shelfLocations.find((s) => s.shelfNo === shelfNo);
    return bay ? (SIZE_TO_ZONE[bay.sizeCategory] || 'S') : 'S';
  }

  function getLoadTier(storedCount, capacityHint) {
    const ratio = storedCount / Math.max(1, capacityHint || 15);
    if (ratio >= 0.85) return 'is-high';
    if (ratio >= 0.65) return 'is-mid';
    return 'is-low';
  }

  function getParcelPhotos(parcelId) {
    return inboundPhotos.filter((ph) => ph.parcelId === parcelId);
  }

  function getPickupRecord(parcelId) {
    return pickupRecords.find((r) => r.parcelId === parcelId) || null;
  }

  function isParcelExpired(parcel, refDate = new Date()) {
    if (!parcel || parcel.parcelStatus !== 0) return false;
    const exp = parseTs(parcel.expireTime);
    return exp ? refDate >= exp : false;
  }

  function isParcelReminderDue(parcel, refDate = new Date()) {
    if (!parcel || parcel.parcelStatus !== 0 || !parcel.shelvedTime || parcel.refusalRequestedAt) return false;
    if (parcel.remindedAt) return false;
    const rem = parseTs(parcel.remindTime);
    const exp = parseTs(parcel.expireTime);
    return Boolean(rem && exp && refDate >= rem && refDate < exp);
  }

  function getParcelLocationText(parcel) {
    if (parcel.parcelStatus === 2) return '已离站出库';
    if (parcel.parcelStatus === 3) return '已退回快递公司';
    if (!parcel.shelvedTime) return `${parcel.shelfNo} · 第 ${parcel.layerNo} 层（待上架）`;
    if (!parcel.isOccupying) return `超期包裹堆（原 ${parcel.shelfNo}-${parcel.layerNo}）`;
    return `${parcel.shelfNo} · 第 ${parcel.layerNo} 层`;
  }

  // Recommend least-loaded shelf bay in zone matching sizeCategory
  function recommendBayForSize(sizeCategory) {
    const targetZone = SIZE_TO_ZONE[sizeCategory] || 'S';
    const candidates = shelfLocations
      .filter((s) => (s.sizeCategory === sizeCategory || getZoneOfShelf(s.shelfNo) === targetZone))
      .sort((a, b) => (a.storedCount / a.capacityHint) - (b.storedCount / b.capacityHint));
    return candidates[0] || shelfLocations[0] || null;
  }

  // Allocate unique 4-digit pickup_suffix on same shelf layer where parcel_status = 0
  function allocatePickupSuffix(shelfNo, layerNo) {
    const used = new Set(
      parcels
        .filter((p) => p.parcelStatus === 0 && p.shelfNo === shelfNo && p.layerNo === Number(layerNo))
        .map((p) => p.pickupSuffix)
    );
    let candidate = state.nextSuffix;
    for (let i = 0; i < 10000; i += 1) {
      const sfx = String(candidate % 10000).padStart(4, '0');
      candidate += 1;
      if (!used.has(sfx)) {
        state.nextSuffix = candidate;
        return sfx;
      }
    }
    return null;
  }

  // Transaction 1: Inbound Registration (+ optional immediate shelving)
  function createInboundParcel({
    waybillNo,
    carrierName,
    recipientMobile,
    sizeCategory,
    packagingStatus,
    shelfNo,
    layerNo,
    photoRef,
    shelveImmediately = true
  }) {
    const cleanWaybill = String(waybillNo || '').trim().toUpperCase();
    const cleanMobile = String(recipientMobile || '').trim();
    if (!cleanWaybill) return { ok: false, message: '请输入快递单号' };
    if (!carrierName) return { ok: false, message: '请选择快递公司' };
    if (parcels.some((p) => p.carrierName === carrierName && p.waybillNo.toUpperCase() === cleanWaybill)) {
      return { ok: false, message: '该快递单号已登记入库，请勿重复提交' };
    }
    if (!/^1[3-9]\d{9}$/.test(cleanMobile)) {
      return { ok: false, message: '请输入正确的11位收件人手机号' };
    }
    const bay = findShelf(shelfNo, layerNo);
    if (!bay) return { ok: false, message: '请选择有效的货架与层号' };
    if (Number(packagingStatus) === 1 && !photoRef) {
      return { ok: false, message: '破损包裹须至少上传一张入库照片存证' };
    }

    const suffix = allocatePickupSuffix(bay.shelfNo, bay.layerNo);
    if (!suffix) return { ok: false, message: `${bay.shelfNo} 第 ${bay.layerNo} 层序号已耗尽，请改选其他层位` };

    const now = new Date();
    const keepHours = 168;
    const remindDt = new Date(now.getTime() + 120 * 3600 * 1000);
    const expireDt = new Date(now.getTime() + keepHours * 3600 * 1000);
    const pickupCode = `${bay.shelfNo}-${bay.layerNo}-${suffix}`;
    const parcelId = `PRC${now.getFullYear()}${pad2(now.getMonth() + 1)}${pad2(now.getDate())}${suffix}${String(parcels.length).padStart(2, '0')}`;
    const matchedUser = userAccounts.find((u) => u.mobile === cleanMobile) || null;
    const op = getCurrentOperator();

    const newParcel = {
      parcelId,
      carrierName,
      waybillNo: cleanWaybill,
      recipientMobile: cleanMobile,
      recipientId: matchedUser ? matchedUser.userId : null,
      shelfNo: bay.shelfNo,
      layerNo: bay.layerNo,
      pickupSuffix: suffix,
      pickupCode,
      sizeCategory: sizeCategory || bay.sizeCategory || '小件',
      packagingStatus: Number(packagingStatus) === 1 ? 1 : 0,
      parcelStatus: 0,
      keepHours,
      inboundTime: formatTimestamp(now),
      remindTime: formatTimestamp(remindDt),
      expireTime: formatTimestamp(expireDt),
      shelvedTime: shelveImmediately ? formatTimestamp(now) : null,
      isOccupying: Boolean(shelveImmediately),
      remindedAt: null,
      refusalRequestedAt: null,
      returnReason: null,
      returnTime: null,
      exceptionType: null,
      exceptionStatus: null,
      exceptionRecord: null,
      responsibleParty: null,
      operatorName: op.operName
    };

    parcels.unshift(newParcel);
    if (shelveImmediately) {
      bay.storedCount += 1;
    }

    if (newParcel.packagingStatus === 1 && photoRef) {
      inboundPhotos.push({
        photoId: state.nextPhotoId++,
        parcelId: newParcel.parcelId,
        photoRef,
        photoTime: newParcel.inboundTime
      });
    }

    return { ok: true, parcel: newParcel, matchedUser };
  }

  // Transaction 2: Confirm Shelving (Idempotent, increments stored_count only once)
  function confirmShelveParcel(parcelId) {
    const p = parcels.find((item) => item.parcelId === parcelId);
    if (!p) return { ok: false, message: '未找到对应包裹' };
    if (p.parcelStatus !== 0) return { ok: false, message: '仅在库待取包裹可执行上架确认' };
    if (p.shelvedTime && p.isOccupying) {
      return { ok: true, alreadyShelved: true, parcel: p };
    }
    const bay = findShelf(p.shelfNo, p.layerNo);
    p.shelvedTime = formatTimestamp(new Date());
    if (!p.isOccupying) {
      p.isOccupying = true;
      if (bay) bay.storedCount += 1;
    }
    return { ok: true, alreadyShelved: false, parcel: p };
  }

  // Helper: safely release shelf count once when leaving original bay
  function releaseShelfOccupationOnce(parcel) {
    if (!parcel || !parcel.isOccupying) return false;
    const bay = findShelf(parcel.shelfNo, parcel.layerNo);
    if (bay && bay.storedCount > 0) {
      bay.storedCount -= 1;
    }
    parcel.isOccupying = false;
    return true;
  }

  // Transaction 3: Supplementary Pickup Registration (漏扫补登出库, pickup_method=3)
  function registerSupplementaryPickup(parcelId, { pickerMobile = '', relation = null } = {}) {
    const p = parcels.find((item) => item.parcelId === parcelId);
    if (!p) return { ok: false, message: '未找到对应包裹记录' };
    if (p.parcelStatus !== 0) {
      return { ok: false, message: `该包裹当前状态为「${PARCEL_STATUS_LABEL[p.parcelStatus]}」，不可重复出库` };
    }
    if (!p.shelvedTime) {
      return { ok: false, message: '该包裹尚未完成上架确认，请先确认上架或核实流向' };
    }
    if (p.refusalRequestedAt) {
      return { ok: false, message: '收件人已提出拒收申请，不可办理出库，请转「拒收退件管理」交接' };
    }
    const existing = getPickupRecord(p.parcelId);
    if (existing) return { ok: false, message: '该包裹已存在出库记录，请勿重复登记' };

    const cleanPickerMobile = String(pickerMobile || '').trim();
    let pickerUser = null;
    if (cleanPickerMobile) {
      if (!/^1[3-9]\d{9}$/.test(cleanPickerMobile)) {
        return { ok: false, message: '实际取件人手机号格式不正确（应为11位手机号或留空）' };
      }
      pickerUser = userAccounts.find((u) => u.mobile === cleanPickerMobile) || null;
      if (!pickerUser) {
        pickerUser = {
          userId: `USR${String(userAccounts.length + 11).padStart(6, '0')}`,
          userName: null,
          mobile: cleanPickerMobile,
          createdAt: formatTimestamp(new Date())
        };
        userAccounts.push(pickerUser);
      }
    }

    let computedRelation = null;
    if (pickerUser) {
      if (relation === 0 || relation === 1) {
        computedRelation = relation;
      } else if (p.recipientId) {
        computedRelation = pickerUser.userId === p.recipientId ? 0 : 1;
      }
    }

    const op = getCurrentOperator();
    const nowTs = formatTimestamp(new Date());
    releaseShelfOccupationOnce(p);
    p.parcelStatus = 2;

    const record = {
      pickupId: state.nextPickupId++,
      parcelId: p.parcelId,
      pickerId: pickerUser ? pickerUser.userId : null,
      pickerMobile: pickerUser ? pickerUser.mobile : null,
      pickupMethod: 3,
      photoRef: null,
      pickerRelation: computedRelation,
      registerTime: nowTs,
      operId: op.operId,
      kioskCode: null
    };
    pickupRecords.unshift(record);

    return { ok: true, parcel: p, record, releasedBay: true };
  }

  // Transaction 4: Retention Reminder SMS (once per parcel)
  function sendRetentionReminder(parcelId) {
    const p = parcels.find((item) => item.parcelId === parcelId);
    if (!p) return { ok: false, message: '未找到对应包裹' };
    if (p.parcelStatus !== 0 || !p.shelvedTime || p.refusalRequestedAt) {
      return { ok: false, message: '该包裹不符合滞留提醒发送条件' };
    }
    if (p.remindedAt) {
      return { ok: false, message: '该包裹已发送过滞留提醒短信，不重复发送' };
    }
    p.remindedAt = formatTimestamp(new Date());
    return { ok: true, parcel: p };
  }

  function batchSendRetentionReminders() {
    const dueList = parcels.filter((p) => isParcelReminderDue(p));
    if (!dueList.length) return { ok: true, count: 0 };
    const nowTs = formatTimestamp(new Date());
    dueList.forEach((p) => {
      p.remindedAt = nowTs;
    });
    return { ok: true, count: dueList.length };
  }

  // Transaction 5: Move Expired Parcel to Overdue Pile (keeps parcel_status=0, decrements bay once)
  function moveToOverduePile(parcelId) {
    const p = parcels.find((item) => item.parcelId === parcelId);
    if (!p) return { ok: false, message: '未找到对应包裹' };
    if (p.parcelStatus !== 0 || !p.shelvedTime) {
      return { ok: false, message: '仅已上架在库包裹可移入超期堆' };
    }
    if (!p.isOccupying) {
      return { ok: false, message: '该包裹已在超期包裹堆，原货架占用已释放' };
    }
    releaseShelfOccupationOnce(p);
    return { ok: true, parcel: p };
  }

  function batchMoveExpiredToOverdue() {
    const targets = parcels.filter((p) => isParcelExpired(p) && p.isOccupying && p.shelvedTime);
    if (!targets.length) return { ok: true, count: 0 };
    targets.forEach((p) => releaseShelfOccupationOnce(p));
    return { ok: true, count: targets.length };
  }

  // Transaction 6: Refusal & Return Handover
  function requestRefusal(parcelId) {
    const p = parcels.find((item) => item.parcelId === parcelId);
    if (!p) return { ok: false, message: '未找到对应包裹' };
    if (p.parcelStatus !== 0 || !p.shelvedTime) {
      return { ok: false, message: '仅在库已上架包裹允许登记拒收申请' };
    }
    if (p.refusalRequestedAt) {
      return { ok: false, message: '该包裹已在待退件清单中' };
    }
    p.refusalRequestedAt = formatTimestamp(new Date());
    return { ok: true, parcel: p };
  }

  function completeReturn(parcelId) {
    const p = parcels.find((item) => item.parcelId === parcelId);
    if (!p) return { ok: false, message: '未找到对应包裹' };
    if (p.parcelStatus !== 0 || !p.refusalRequestedAt) {
      return { ok: false, message: '仅已提出拒收且待退的包裹可登记退件完成' };
    }
    const released = releaseShelfOccupationOnce(p);
    p.parcelStatus = 3;
    p.returnReason = 1;
    p.returnTime = formatTimestamp(new Date());
    return { ok: true, parcel: p, released };
  }

  function batchReturnByCarrier(carrierName) {
    const pending = parcels.filter(
      (p) => p.parcelStatus === 0 && p.refusalRequestedAt && p.carrierName === carrierName
    );
    if (!pending.length) return { ok: true, count: 0 };
    const nowTs = formatTimestamp(new Date());
    pending.forEach((p) => {
      releaseShelfOccupationOnce(p);
      p.parcelStatus = 3;
      p.returnReason = 1;
      p.returnTime = nowTs;
    });
    return { ok: true, count: pending.length };
  }

  // Transaction 7: Exception Investigation & Resolution
  function upsertException(parcelId, { exceptionType, exceptionStatus, note, responsibleParty, resolutionAction = 'none' }) {
    const p = parcels.find((item) => item.parcelId === parcelId);
    if (!p) return { ok: false, message: '未找到对应包裹' };
    const cleanNote = String(note || '').trim();
    if (!cleanNote && !p.exceptionRecord) {
      return { ok: false, message: '请填写问题描述或调查情况记录' };
    }

    const op = getCurrentOperator();
    const nowTs = formatTimestamp(new Date());
    p.exceptionType = Number(exceptionType);
    p.exceptionStatus = Number(exceptionStatus);

    if (cleanNote) {
      const entry = `[${nowTs}] ${op.operName}：${cleanNote}`;
      p.exceptionRecord = p.exceptionRecord ? `${p.exceptionRecord}\n${entry}` : entry;
    }

    const cleanParty = String(responsibleParty || '').trim();
    p.responsibleParty = cleanParty || null;

    let linkedMsg = '';
    if (resolutionAction === 'outbound' && p.parcelStatus === 0 && !p.refusalRequestedAt) {
      const res = registerSupplementaryPickup(p.parcelId);
      if (res.ok) linkedMsg = '，已同步补登出库并释放库位';
    } else if (resolutionAction === 'return' && p.parcelStatus === 0) {
      if (!p.refusalRequestedAt) p.refusalRequestedAt = nowTs;
      const res = completeReturn(p.parcelId);
      if (res.ok) linkedMsg = '，已同步登记退回并释放库位';
    }

    return { ok: true, parcel: p, linkedMsg };
  }

  // Transaction 8: Send Order Workflow (Arrival -> Verify -> Weigh & Charge -> Pay -> Collect / Cancel)
  function findTariffForCarrier(carrierName) {
    return tariffStandards.find((t) => t.carrierName === carrierName && t.isEnabled) || null;
  }

  function calculateFeeByTariff(tariff, weightKg) {
    const w = Number(weightKg);
    if (!tariff || !Number.isFinite(w) || w <= 0) return null;
    const extraUnits = Math.max(0, Math.ceil(w - 1));
    return Number((tariff.baseFee + extraUnits * tariff.stepFee).toFixed(2));
  }

  function processSendVerification(orderId, { identityResult, inspectionResult, actualWeight, actualFee }) {
    const ord = sendOrders.find((o) => o.orderId === orderId);
    if (!ord) return { ok: false, message: '未找到对应寄件订单' };
    if (ord.orderStatus !== 0) {
      return { ok: false, message: `订单当前为「${ORDER_STATUS_LABEL[ord.orderStatus]}」，不可重新核验` };
    }
    const op = getCurrentOperator();
    if (!ord.arrivalTime) {
      ord.arrivalTime = formatTimestamp(new Date());
    }
    ord.identityResult = Number(identityResult);
    ord.inspectionResult = Number(inspectionResult);

    if (ord.inspectionResult === 0) {
      ord.orderStatus = 4; // 已拒收
      ord.actualWeight = null;
      ord.actualFee = null;
      return { ok: true, rejected: true, order: ord, message: `经办人 ${op.operName} 开箱验视不通过，订单已置为「已拒收」` };
    }
    if (ord.identityResult === 0) {
      return { ok: true, identityFailed: true, order: ord, message: '实名核验未通过，请寄件人补全实名证件后再继续办理' };
    }

    const w = Number(actualWeight);
    const fee = Number(actualFee);
    if (!Number.isFinite(w) || w <= 0) {
      return { ok: false, message: '请输入有效的实际重量（kg，大于 0）' };
    }
    if (!Number.isFinite(fee) || fee < 0) {
      return { ok: false, message: '请输入有效的实际运费（元）' };
    }
    ord.actualWeight = Number(w.toFixed(3));
    ord.actualFee = Number(fee.toFixed(2));
    return { ok: true, readyToPay: true, order: ord, message: `称重 ${ord.actualWeight} kg，核算运费 ¥${ord.actualFee.toFixed(2)}，已推送线上支付` };
  }

  function confirmSendPayment(orderId) {
    const ord = sendOrders.find((o) => o.orderId === orderId);
    if (!ord) return { ok: false, message: '未找到对应订单' };
    if (ord.orderStatus === 3) {
      ord.latePayFlag = true;
      return { ok: false, latePay: true, message: '该订单已取消，收到迟到支付回执请按规则保持已取消并转线下人工原路退回' };
    }
    if (ord.orderStatus !== 0 || ord.identityResult !== 1 || ord.inspectionResult !== 1 || ord.actualFee === null) {
      return { ok: false, message: '须先完成实名核验、验视通过并核算实际运费后方可确认支付' };
    }
    const prefixMap = {
      '顺丰速运': 'SF',
      '中通快递': 'ZT',
      '圆通速递': 'YT',
      '京东物流': 'JDVA',
      '韵达快递': 'YD',
      '邮政EMS': 'EM',
      '极兔速递': 'JT'
    };
    const prefix = prefixMap[ord.carrierName] || 'EX';
    ord.orderStatus = 1;
    ord.payTime = formatTimestamp(new Date());
    ord.waybillNo = `${prefix}${Date.now().toString().slice(-11)}`;
    return { ok: true, order: ord };
  }

  function confirmSendCollect(orderId) {
    const ord = sendOrders.find((o) => o.orderId === orderId);
    if (!ord) return { ok: false, message: '未找到对应订单' };
    if (ord.orderStatus !== 1) return { ok: false, message: '仅已支付打印面单的订单可执行揽收登记' };
    ord.orderStatus = 2;
    ord.collectTime = formatTimestamp(new Date());
    return { ok: true, order: ord };
  }

  function batchCollectByCarrier(carrierName) {
    const ready = sendOrders.filter((o) => o.orderStatus === 1 && o.carrierName === carrierName);
    if (!ready.length) return { ok: true, count: 0 };
    const nowTs = formatTimestamp(new Date());
    ready.forEach((o) => {
      o.orderStatus = 2;
      o.collectTime = nowTs;
    });
    return { ok: true, count: ready.length };
  }

  function cancelSendOrder(orderId, cancelReason = 0) {
    const ord = sendOrders.find((o) => o.orderId === orderId);
    if (!ord) return { ok: false, message: '未找到对应订单' };
    if (ord.orderStatus !== 0) {
      return { ok: false, message: '仅「待寄出」订单支持系统取消，已支付订单请转线下退款处理' };
    }
    if (Number(cancelReason) === 1 && ord.arrivalTime) {
      return { ok: false, message: '该订单已到站，不可触发「超时未到站」自动取消' };
    }
    ord.orderStatus = 3;
    ord.cancelReason = Number(cancelReason);
    return { ok: true, order: ord };
  }

  function isOrderTimedOut(ord, refDate = new Date()) {
    if (!ord || ord.orderStatus !== 0 || ord.arrivalTime) return false;
    const dl = parseTs(ord.arrivalDeadline);
    return Boolean(dl && refDate >= dl);
  }

  function batchCancelTimedOutOrders() {
    const targets = sendOrders.filter((o) => isOrderTimedOut(o));
    if (!targets.length) return { ok: true, count: 0 };
    targets.forEach((o) => {
      o.orderStatus = 3;
      o.cancelReason = 1;
    });
    return { ok: true, count: targets.length };
  }

  // Transaction 9: Master Data (shelf_location + tariff_standard)
  function saveShelfBay({ shelfNo, layerNo, sizeCategory, storedCount }) {
    const cleanShelf = String(shelfNo || '').trim().toUpperCase();
    const layer = Number(layerNo);
    const count = Number(storedCount);
    if (!cleanShelf || cleanShelf.includes('-')) {
      return { ok: false, message: '货架号非空且不得包含短横线 "-"' };
    }
    if (!Number.isInteger(layer) || layer <= 0) {
      return { ok: false, message: '层号须为正整数' };
    }
    if (!Number.isInteger(count) || count < 0) {
      return { ok: false, message: '存放数量须为非负整数' };
    }
    const zone = getZoneOfShelf(cleanShelf);
    const cap = ZONE_META[zone]?.capacityPerLayer || 12;
    const existing = findShelf(cleanShelf, layer);
    if (existing) {
      existing.sizeCategory = sizeCategory || existing.sizeCategory;
      existing.storedCount = count;
      return { ok: true, updated: true, bay: existing };
    }
    const created = {
      shelfNo: cleanShelf,
      layerNo: layer,
      storedCount: count,
      sizeCategory: sizeCategory || ZONE_TO_SIZE[zone] || '中件',
      capacityHint: cap
    };
    shelfLocations.push(created);
    shelfLocations.sort((a, b) => a.shelfNo.localeCompare(b.shelfNo) || b.layerNo - a.layerNo);
    return { ok: true, updated: false, bay: created };
  }

  function deleteShelfBay(shelfNo, layerNo) {
    const referenced = parcels.some((p) => p.shelfNo === shelfNo && p.layerNo === Number(layerNo));
    if (referenced) {
      return { ok: false, message: `库位 ${shelfNo} 第 ${layerNo} 层已有包裹历史记录引用，受外键保护禁止删除` };
    }
    const idx = shelfLocations.findIndex((s) => s.shelfNo === shelfNo && s.layerNo === Number(layerNo));
    if (idx === -1) return { ok: false, message: '未找到指定库位' };
    shelfLocations.splice(idx, 1);
    return { ok: true };
  }

  function saveTariffStandard({ tariffId, carrierName, applyCondition, billingRule, baseFee, stepFee, isEnabled }) {
    const cleanCond = String(applyCondition || '').trim();
    const cleanRule = String(billingRule || '').trim();
    if (!carrierName || !cleanCond || !cleanRule) {
      return { ok: false, message: '请完整填写快递公司、适用条件及计费规则' };
    }

    if (tariffId) {
      const old = tariffStandards.find((t) => t.tariffId === Number(tariffId));
      if (!old) return { ok: false, message: '未找到原资费标准' };
      const usedByOrder = sendOrders.some((o) => o.tariffId === old.tariffId);
      if (usedByOrder) {
        // Retain historical tariff snapshot referenced by existing send_order
        old.isEnabled = false;
        const nextVersion = {
          tariffId: state.nextTariffId++,
          carrierName,
          applyCondition: cleanCond,
          billingRule: cleanRule,
          baseFee: Number(baseFee) || old.baseFee || 8,
          stepFee: Number(stepFee) || old.stepFee || 3,
          isEnabled: isEnabled !== false
        };
        tariffStandards.unshift(nextVersion);
        return { ok: true, versioned: true, tariff: nextVersion };
      }
      old.carrierName = carrierName;
      old.applyCondition = cleanCond;
      old.billingRule = cleanRule;
      old.baseFee = Number(baseFee) || old.baseFee;
      old.stepFee = Number(stepFee) || old.stepFee;
      old.isEnabled = Boolean(isEnabled);
      return { ok: true, versioned: false, tariff: old };
    }

    const created = {
      tariffId: state.nextTariffId++,
      carrierName,
      applyCondition: cleanCond,
      billingRule: cleanRule,
      baseFee: Number(baseFee) || 8,
      stepFee: Number(stepFee) || 3,
      isEnabled: isEnabled !== false
    };
    tariffStandards.unshift(created);
    return { ok: true, tariff: created };
  }

  function toggleTariffEnabled(tariffId) {
    const t = tariffStandards.find((item) => item.tariffId === Number(tariffId));
    if (!t) return { ok: false };
    t.isEnabled = !t.isEnabled;
    return { ok: true, tariff: t };
  }

  // Transaction 10: User Account Phone Verification & Pending Parcel Linking / Rebind
  function registerOrVerifyUserMobile(mobile, userName = null) {
    const cleanMobile = String(mobile || '').trim();
    if (!/^1[3-9]\d{9}$/.test(cleanMobile)) {
      return { ok: false, message: '请输入正确的11位手机号' };
    }
    const cleanName = userName && String(userName).trim() ? String(userName).trim() : null;
    let account = userAccounts.find((u) => u.mobile === cleanMobile);
    let isNew = false;

    if (!account) {
      isNew = true;
      account = {
        userId: `USR${Date.now().toString().slice(-6)}`,
        userName: cleanName,
        mobile: cleanMobile,
        createdAt: formatTimestamp(new Date())
      };
      userAccounts.unshift(account);
    } else if (cleanName && !account.userName) {
      account.userName = cleanName;
    }

    // Associate any pending parcels matching this verified mobile where recipientId IS NULL
    let linkedCount = 0;
    parcels.forEach((p) => {
      if (p.recipientMobile === cleanMobile && !p.recipientId) {
        p.recipientId = account.userId;
        linkedCount += 1;
      }
    });

    return { ok: true, account, isNew, linkedCount };
  }

  function rebindUserMobile(userId, newMobile) {
    const cleanMobile = String(newMobile || '').trim();
    if (!/^1[3-9]\d{9}$/.test(cleanMobile)) {
      return { ok: false, message: '请输入正确的11位新手机号' };
    }
    const account = userAccounts.find((u) => u.userId === userId);
    if (!account) return { ok: false, message: '未找到该用户账户' };
    if (userAccounts.some((u) => u.mobile === cleanMobile && u.userId !== userId)) {
      return { ok: false, message: `手机号 ${cleanMobile} 已绑定其他账户，违反 ux_user_mobile 唯一约束` };
    }
    account.mobile = cleanMobile;
    let linkedCount = 0;
    parcels.forEach((p) => {
      if (p.recipientMobile === cleanMobile && !p.recipientId) {
        p.recipientId = account.userId;
        linkedCount += 1;
      }
    });
    return { ok: true, account, linkedCount };
  }

  // Expose store on HduApp
  HduApp.store = {
    CARRIER_ICONS,
    CARRIER_NAMES,
    ZONE_META,
    SIZE_TO_ZONE,
    ZONE_TO_SIZE,
    PARCEL_STATUS_LABEL,
    PACKAGING_STATUS_LABEL,
    PICKUP_METHOD_LABEL,
    PICKER_RELATION_LABEL,
    EXCEPTION_TYPE_LABEL,
    EXCEPTION_STATUS_LABEL,
    ORDER_STATUS_LABEL,
    CANCEL_REASON_LABEL,
    state,
    operators,
    userAccounts,
    shelfLocations,
    tariffStandards,
    parcels,
    inboundPhotos,
    pickupRecords,
    sendOrders,
    getCurrentOperator,
    setCurrentOperator,
    addOperator,
    findShelf,
    getZoneOfShelf,
    getLoadTier,
    getParcelPhotos,
    getPickupRecord,
    isParcelExpired,
    isParcelReminderDue,
    isOrderTimedOut,
    getParcelLocationText,
    recommendBayForSize,
    createInboundParcel,
    confirmShelveParcel,
    registerSupplementaryPickup,
    sendRetentionReminder,
    batchSendRetentionReminders,
    moveToOverduePile,
    batchMoveExpiredToOverdue,
    requestRefusal,
    completeReturn,
    batchReturnByCarrier,
    upsertException,
    findTariffForCarrier,
    calculateFeeByTariff,
    processSendVerification,
    confirmSendPayment,
    confirmSendCollect,
    batchCollectByCarrier,
    cancelSendOrder,
    batchCancelTimedOutOrders,
    saveShelfBay,
    deleteShelfBay,
    saveTariffStandard,
    toggleTariffEnabled,
    registerOrVerifyUserMobile,
    rebindUserMobile
  };

  HduApp.util = {
    escapeHtml,
    pad2,
    formatTimestamp,
    formatShortTime,
    parseTs,
    maskMobile,
    renderCarrierHtml,
    renderBarcodeSvg
  };
})();
