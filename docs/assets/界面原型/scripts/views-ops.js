/* ==========================================================================
   杭电云驿 · 日常包裹流转四模块视图
   1. #inbound   到件总览（入库登记 + 货架实时图 + 到件台账）
   2. #outbound  出库总览（漏扫核实补登 + 自助出库机核验流 + 出库台账）
   3. #retention 滞留与超期（滞留短信调度 + 超期移架 + 滞留台账）
   4. #return    拒收退件（拒收交接台 + 按快递公司待退看板 + 退件台账）
   ========================================================================== */

(() => {
  'use strict';

  const HduApp = (window.HduApp = window.HduApp || {});

  // Local per-view UI states
  const opsUi = {
    inbound: {
      selectedSize: '小件',
      selectedCondition: 0,
      selectedShelfNo: 'S02',
      selectedLayerNo: 2,
      zoneFilter: 'ALL',
      damagePhotoDataUrl: null,
      damagePhotoName: '',
      search: '',
      carrier: 'ALL',
      statusFilter: 'ALL',
      bayFilter: null,
      sortField: 'inboundTime',
      sortDir: 'desc',
      page: 1,
      draftWaybill: '',
      draftCarrier: '',
      draftMobile: ''
    },
    outbound: {
      selectedParcelId: '',
      methodFilter: 'ALL',
      carrier: 'ALL',
      search: ''
    },
    retention: {
      tab: 'ATTENTION', // ATTENTION | REMIND_DUE | REMINDED | OVERDUE_SHELF | OVERDUE_PILE
      carrier: 'ALL',
      search: ''
    },
    returnView: {
      selectedParcelId: '',
      assistParcelId: '',
      tab: 'ALL', // ALL | PENDING | RETURNED
      carrier: 'ALL',
      search: ''
    }
  };

  // ========================================================================
  // 1. View: #inbound — 到件总览
  // ========================================================================

  function renderInboundView(container) {
    const store = HduApp.store;
    const u = HduApp.util;
    const ui = HduApp.ui;
    const s = opsUi.inbound;

    if (!store.findShelf(s.selectedShelfNo, s.selectedLayerNo)) {
      const rec = store.recommendBayForSize(s.selectedSize);
      if (rec) {
        s.selectedShelfNo = rec.shelfNo;
        s.selectedLayerNo = rec.layerNo;
      }
    }

    const totalStored = store.shelfLocations.reduce((acc, bay) => acc + bay.storedCount, 0);
    const damagedCount = store.parcels.filter((p) => p.packagingStatus === 1).length;
    const todayInboundCount = 400 + store.parcels.length;

    ui.setBanner('到件总览', [
      { label: '今日入库', value: todayInboundCount, unit: '件' },
      { label: '在库待取', value: totalStored, unit: '件' },
      { label: '破损建档', value: damagedCount, unit: '件' }
    ]);

    container.innerHTML = `
      <section class="workbench-grid" aria-label="入库采集与货架调度">
        <!-- Left (5fr): Clean PC Admin Inbound Form (No Scan Controls) -->
        <article class="sheet panel-inbound" data-reveal style="--reveal-index: 0">
          <div class="sheet-header">
            <h2>入库登记</h2>
          </div>

          <form id="inboundForm" class="inbound-form" novalidate>
            <div class="form-row-2 is-waybill">
              <div class="field-group">
                <label class="field-label" for="waybillNo">快递单号 <span class="required-mark" aria-hidden="true">*</span></label>
                <input id="waybillNo" class="input-ctrl mono" type="text" placeholder="输入快递单号" autocomplete="off" value="${u.escapeHtml(s.draftWaybill)}" />
                <p id="waybillNoError" class="field-error" hidden></p>
              </div>

              <div class="field-group">
                <label class="field-label" id="carrierFieldLabel" for="carrierTrigger">快递公司 <span class="required-mark" aria-hidden="true">*</span></label>
                <div class="carrier-select" id="inboundCarrierSelect">
                  <input type="hidden" id="carrierName" value="${u.escapeHtml(s.draftCarrier)}" />
                  <button type="button" id="carrierTrigger" class="carrier-select-trigger input-ctrl" aria-haspopup="listbox" aria-expanded="false" aria-labelledby="carrierFieldLabel carrierTrigger">
                    <span class="carrier-trigger-content"><span class="carrier-placeholder">请选择快递公司</span></span>
                    <svg class="select-chevron" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="6 9 12 15 18 9" /></svg>
                  </button>
                  <ul id="carrierListbox" class="carrier-dropdown" role="listbox" aria-label="选择快递公司" hidden></ul>
                </div>
                <p id="carrierNameError" class="field-error" hidden></p>
              </div>
            </div>

            <div class="form-row-2 is-recipient">
              <div class="field-group">
                <label class="field-label" for="recipientMobile">收件人手机号 <span class="required-mark" aria-hidden="true">*</span></label>
                <input id="recipientMobile" class="input-ctrl mono" type="tel" inputmode="numeric" maxlength="11" placeholder="11位收件手机号" autocomplete="off" value="${u.escapeHtml(s.draftMobile)}" />
                <p id="recipientMobileError" class="field-error" hidden></p>
              </div>

              <div class="field-group">
                <span class="field-label" id="sizeGroupLabel">包裹尺寸</span>
                <div class="segmented-group" role="radiogroup" aria-labelledby="sizeGroupLabel">
                  <button type="button" class="seg-btn ${s.selectedSize === '小件' ? 'is-selected' : ''}" data-size="小件" role="radio" aria-checked="${s.selectedSize === '小件'}">小件 · S区</button>
                  <button type="button" class="seg-btn ${s.selectedSize === '中件' ? 'is-selected' : ''}" data-size="中件" role="radio" aria-checked="${s.selectedSize === '中件'}">中件 · M区</button>
                  <button type="button" class="seg-btn ${s.selectedSize === '大件' ? 'is-selected' : ''}" data-size="大件" role="radio" aria-checked="${s.selectedSize === '大件'}">大件 · L区</button>
                </div>
              </div>
            </div>

            <div class="field-group">
              <span class="field-label" id="pkgConditionLabel">外包装状况</span>
              <div class="segmented-group is-two-col" role="radiogroup" aria-labelledby="pkgConditionLabel">
                <button type="button" class="seg-btn ${s.selectedCondition === 0 ? 'is-selected' : ''}" data-condition="0" role="radio" aria-checked="${s.selectedCondition === 0}">
                  <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M20 6 9 17l-5-5" /></svg>
                  <span>包装完好</span>
                </button>
                <button type="button" class="seg-btn is-hazard-opt ${s.selectedCondition === 1 ? 'is-selected' : ''}" data-condition="1" role="radio" aria-checked="${s.selectedCondition === 1}">
                  <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3Z" /><line x1="12" y1="9" x2="12" y2="13" /><line x1="12" y1="17" x2="12.01" y2="17" /></svg>
                  <span>外包装破损</span>
                </button>
              </div>
            </div>

            <div id="damageEvidencePanel" class="damage-panel" ${s.selectedCondition === 1 ? '' : 'hidden'}>
              <div class="damage-thumb-wrap photo-frame">
                <img id="damageUploadImg" class="damage-upload-img" alt="破损包裹入库照片" ${s.damagePhotoDataUrl && s.damagePhotoDataUrl !== 'sample:inspection' ? `src="${u.escapeHtml(s.damagePhotoDataUrl)}"` : 'hidden'} />
                <svg id="damageFallbackSvg" class="damage-fallback-svg" viewBox="0 0 160 110" fill="none" aria-hidden="true" ${s.damagePhotoDataUrl && s.damagePhotoDataUrl !== 'sample:inspection' ? 'style="display:none"' : ''}>
                  <rect width="160" height="110" fill="#2A3138" />
                  <path d="M0 22H160M0 44H160M0 66H160M0 88H160M32 0V110M64 0V110M96 0V110M128 0V110" stroke="#4F5A66" stroke-width="0.6" />
                  <rect x="34" y="24" width="92" height="62" rx="2" fill="#C4A076" stroke="#181C20" stroke-width="1.2" />
                  <path d="M34 46L58 58L45 78" fill="#8C4830" stroke="#B42318" stroke-width="1.4" />
                  <path d="M72 24V86" stroke="#E5D5BE" stroke-width="4" stroke-opacity="0.5" />
                  <text x="8" y="102" fill="#B8C2CC" font-family="IBM Plex Mono, monospace" font-size="8">BENCH-CAM 01</text>
                </svg>
              </div>
              <div class="damage-meta">
                <div class="damage-title">破损存证</div>
                <p id="damagePhotoStatus" class="damage-status">${s.damagePhotoDataUrl ? '已关联验视照片存档' : '请上传照片或选用验视台示例图'}</p>
                <div class="damage-actions">
                  <label class="btn btn-outline btn-sm" for="damagePhotoInput">
                    <input id="damagePhotoInput" type="file" accept="image/*" hidden />
                    <span>上传照片</span>
                  </label>
                  <button id="useSamplePhotoBtn" class="btn btn-outline btn-sm" type="button">示例照片</button>
                </div>
                <p id="damagePhotoError" class="field-error" hidden></p>
              </div>
            </div>

            <div class="field-group">
              <span class="field-label">货架库位 <span class="required-mark" aria-hidden="true">*</span></span>
              <div class="shelf-binding-bar">
                <div class="shelf-binding-info">
                  <span id="selectedBayCoord" class="shelf-coord-pill mono"></span>
                  <span id="selectedBayMeta" class="shelf-cap-meta tabular-nums"></span>
                </div>
                <button id="autoRecommendBtn" class="btn btn-ghost btn-sm" type="button" data-magnetic>推荐库位</button>
              </div>
              <p id="shelfLocationError" class="field-error" hidden></p>
            </div>

            <div class="thermal-preview-tray" aria-label="取件码标签实时预览">
              <div class="thermal-sticker">
                <div class="sticker-head">
                  <span class="sticker-station">杭电云驿 · 下沙校区站</span>
                  <span id="stickerZoneBadge" class="sticker-zone"></span>
                </div>
                <div class="sticker-code-row">
                  <span id="previewPickupCode" class="sticker-code mono"></span>
                  <span id="stickerDamageFlag" class="sticker-damage-tag" hidden>外包装破损</span>
                </div>
                <div class="sticker-meta mono">
                  <span id="stickerCarrier" class="carrier-inline"></span>
                  <span id="stickerMobile"></span>
                  <span id="stickerTime"></span>
                </div>
                <svg id="previewBarcodeSvg" class="sticker-barcode" viewBox="0 0 260 28" preserveAspectRatio="none" aria-hidden="true"></svg>
              </div>
            </div>

            <div class="form-actions">
              <button id="submitInboundBtn" class="btn btn-primary btn-block" type="submit" data-magnetic>
                <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 5v14" /><path d="M5 12h14" /></svg>
                <span>确认入库</span>
              </button>
              <div class="form-secondary-actions">
                <button id="printPreviewBtn" class="btn btn-outline" type="button" data-magnetic>打印标签</button>
                <button id="misrouteBtn" class="btn btn-outline btn-danger-ghost" type="button" data-magnetic>错投退回</button>
              </div>
            </div>
          </form>
        </article>

        <!-- Right (7fr): Interactive S / M / L Shelf Real-Time Diagram -->
        <article class="matrix-tray" data-reveal style="--reveal-index: 1" aria-label="货架实时图">
          <div class="matrix-core" data-spotlight-core>
            <img class="matrix-bg-img" data-slot="assets/images/bg-drafting-texture.png" alt="" hidden />
            <span class="reg-mark reg-tl" aria-hidden="true">+</span>
            <span class="reg-mark reg-tr" aria-hidden="true">+</span>
            <span class="reg-mark reg-bl" aria-hidden="true">+</span>
            <span class="reg-mark reg-br" aria-hidden="true">+</span>

            <div class="matrix-header">
              <h2>货架实时图</h2>
              <div class="segmented-group" role="tablist" aria-label="按区域筛选货架">
                <button type="button" class="seg-btn ${s.zoneFilter === 'ALL' ? 'is-selected' : ''}" data-zone-filter="ALL" role="tab">全部</button>
                <button type="button" class="seg-btn ${s.zoneFilter === 'S' ? 'is-selected' : ''}" data-zone-filter="S" role="tab">S区 小件</button>
                <button type="button" class="seg-btn ${s.zoneFilter === 'M' ? 'is-selected' : ''}" data-zone-filter="M" role="tab">M区 中件</button>
                <button type="button" class="seg-btn ${s.zoneFilter === 'L' ? 'is-selected' : ''}" data-zone-filter="L" role="tab">L区 大件</button>
              </div>
            </div>

            <div id="shelfMatrixContainer" class="shelf-matrix-zones"></div>

            <div id="bayTelemetryBar" class="bay-telemetry-bar">
              <div class="bay-telemetry-left">
                <span class="telemetry-badge mono" id="telemetryBayCode">-</span>
                <span id="telemetryBayDetail" class="bay-telemetry-text tabular-nums">-</span>
              </div>
              <button id="filterByBayBtn" class="btn btn-outline btn-sm" type="button" data-magnetic>查看该层</button>
            </div>
          </div>
        </article>
      </section>

      <!-- Full-Width Inbound Ledger Table -->
      <section class="sheet panel-ledger" data-reveal style="--reveal-index: 0" aria-label="到件台账">
        <div class="ledger-head">
          <div class="ledger-title-group">
            <h2>到件台账</h2>
            <span class="ledger-count-pill tabular-nums">共 <strong id="ledgerTotalCount">0</strong> 条</span>
            <span id="activeBayFilterChip" class="active-filter-chip" hidden>
              <span id="activeBayFilterText" class="mono"></span>
              <button id="clearBayFilterBtn" type="button" aria-label="取消库位筛选">&times;</button>
            </span>
          </div>

          <div class="ledger-controls">
            <div class="search-box">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="11" cy="11" r="8" /><line x1="21" y1="21" x2="16.65" y2="16.65" /></svg>
              <input id="inboundSearchInput" class="search-input" type="search" placeholder="单号 / 取件码 / 手机" value="${u.escapeHtml(s.search)}" />
            </div>

            <div class="carrier-select filter-carrier-select">
              <button type="button" id="inboundTableCarrierTrigger" class="carrier-select-trigger input-ctrl filter-select" aria-haspopup="listbox" aria-expanded="false">
                <span class="carrier-trigger-content">全部快递公司</span>
                <svg class="select-chevron" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="6 9 12 15 18 9" /></svg>
              </button>
              <ul id="inboundTableCarrierListbox" class="carrier-dropdown" role="listbox" hidden></ul>
            </div>
          </div>
        </div>

        <div id="inboundStatusRow" class="status-filter-row" role="tablist"></div>

        <div class="table-wrap">
          <table class="ledger-table">
            <thead>
              <tr>
                <th>取件码</th>
                <th>快递单号 / 快递公司</th>
                <th>收件人手机号</th>
                <th>库位 / 尺寸</th>
                <th>外包装</th>
                <th>
                  <button id="sortTimeBtn" class="sort-btn" type="button">
                    <span>入库时间</span><span class="sort-indicator">${s.sortField === 'inboundTime' ? (s.sortDir === 'desc' ? '↓' : '↑') : '↕'}</span>
                  </button>
                </th>
                <th>
                  <button id="sortStatusBtn" class="sort-btn" type="button">
                    <span>包裹状态</span><span class="sort-indicator">${s.sortField === 'status' ? (s.sortDir === 'desc' ? '↓' : '↑') : '↕'}</span>
                  </button>
                </th>
                <th class="col-actions">操作</th>
              </tr>
            </thead>
            <tbody id="inboundTableBody"></tbody>
          </table>
        </div>

        <div id="inboundEmptyState" class="empty-state" hidden>
          <p class="empty-title">暂无匹配包裹</p>
          <button id="resetInboundFilterBtn" class="btn btn-outline btn-sm" type="button">清空筛选</button>
        </div>

        <footer class="ledger-footer">
          <span id="inboundPaginationInfo" class="pagination-info tabular-nums"></span>
          <div id="inboundPaginationControls" class="pagination-controls"></div>
        </footer>
      </section>
    `;

    // Helper closures for inbound view
    const waybillEl = document.getElementById('waybillNo');
    const carrierHiddenEl = document.getElementById('carrierName');
    const mobileEl = document.getElementById('recipientMobile');
    const waybillErrEl = document.getElementById('waybillNoError');
    const carrierErrEl = document.getElementById('carrierNameError');
    const mobileErrEl = document.getElementById('recipientMobileError');
    const shelfErrEl = document.getElementById('shelfLocationError');
    const photoErrEl = document.getElementById('damagePhotoError');

    const inboundCarrierApi = ui.createCarrierDropdown({
      triggerEl: document.getElementById('carrierTrigger'),
      listboxEl: document.getElementById('carrierListbox'),
      options: store.CARRIER_NAMES.map((name) => ({ value: name, label: name, icon: store.CARRIER_ICONS[name] })),
      initialValue: s.draftCarrier,
      placeholder: '请选择快递公司',
      onSelect: (val) => {
        s.draftCarrier = val;
        carrierHiddenEl.value = val;
        clearErrors();
        updateStickerPreview();
      }
    });

    const tableCarrierApi = ui.createCarrierDropdown({
      triggerEl: document.getElementById('inboundTableCarrierTrigger'),
      listboxEl: document.getElementById('inboundTableCarrierListbox'),
      options: [
        { value: 'ALL', label: '全部快递公司', icon: null },
        ...store.CARRIER_NAMES.map((name) => ({ value: name, label: name, icon: store.CARRIER_ICONS[name] }))
      ],
      initialValue: s.carrier,
      placeholder: '全部快递公司',
      onSelect: (val) => {
        s.carrier = val;
        s.page = 1;
        renderLedgerTable();
      }
    });

    function clearErrors() {
      [[waybillEl, waybillErrEl], [document.getElementById('carrierTrigger'), carrierErrEl], [mobileEl, mobileErrEl]].forEach(([ip, err]) => {
        ip.removeAttribute('aria-invalid');
        err.hidden = true;
      });
      shelfErrEl.hidden = true;
      photoErrEl.hidden = true;
    }

    function updateStickerPreview() {
      const bay = store.findShelf(s.selectedShelfNo, s.selectedLayerNo);
      const zone = bay ? store.getZoneOfShelf(bay.shelfNo) : store.SIZE_TO_ZONE[s.selectedSize];
      const suffix = String(store.state.nextSuffix).padStart(4, '0');
      const code = bay ? `${bay.shelfNo}-${bay.layerNo}-${suffix}` : `--- - -${suffix}`;

      document.getElementById('previewPickupCode').textContent = code;
      document.getElementById('stickerZoneBadge').textContent = `${store.ZONE_TO_SIZE[zone]} · ${zone}区`;
      document.getElementById('stickerCarrier').innerHTML = u.renderCarrierHtml(carrierHiddenEl.value, '待选快递公司');
      document.getElementById('stickerMobile').textContent = u.maskMobile(mobileEl.value.trim());
      document.getElementById('stickerTime').textContent = u.formatShortTime();
      document.getElementById('stickerDamageFlag').hidden = s.selectedCondition !== 1;
      u.renderBarcodeSvg(document.getElementById('previewBarcodeSvg'), code);
    }

    function renderBayTelemetry() {
      const bay = store.findShelf(s.selectedShelfNo, s.selectedLayerNo);
      const btn = document.getElementById('filterByBayBtn');
      if (!bay) return;
      const zone = store.getZoneOfShelf(bay.shelfNo);
      const sizeText = store.ZONE_TO_SIZE[zone];
      document.getElementById('telemetryBayCode').textContent = `${bay.shelfNo}-L${bay.layerNo}`;
      document.getElementById('telemetryBayDetail').textContent = `${bay.shelfNo} 第 ${bay.layerNo} 层 · 在架 ${bay.storedCount} 件 · ${sizeText}区`;
      document.getElementById('selectedBayCoord').textContent = `${bay.shelfNo} · 第 ${bay.layerNo} 层`;
      document.getElementById('selectedBayMeta').textContent = `当前 ${bay.storedCount} 件 · ${sizeText}区`;
      const isFiltered = s.bayFilter && s.bayFilter.shelfNo === bay.shelfNo && s.bayFilter.layerNo === bay.layerNo;
      btn.textContent = isFiltered ? '取消筛选' : '查看该层';
    }

    function renderShelfMatrix() {
      const zonesToShow = s.zoneFilter === 'ALL' ? ['S', 'M', 'L'] : [s.zoneFilter];
      const recommendedZone = store.SIZE_TO_ZONE[s.selectedSize];
      const containerEl = document.getElementById('shelfMatrixContainer');

      containerEl.innerHTML = zonesToShow.map((zone) => {
        const meta = store.ZONE_META[zone];
        const zoneBays = store.shelfLocations.filter((b) => store.getZoneOfShelf(b.shelfNo) === zone);
        const shelfNames = Array.from(new Set(zoneBays.map((b) => b.shelfNo))).sort();
        const zoneStored = zoneBays.reduce((sum, b) => sum + b.storedCount, 0);
        const isRec = recommendedZone === zone;

        const racksHtml = shelfNames.map((shelfNo) => {
          const layers = zoneBays.filter((b) => b.shelfNo === shelfNo).sort((a, b) => b.layerNo - a.layerNo);
          const layersHtml = layers.map((bay) => {
            const isSel = s.selectedShelfNo === bay.shelfNo && s.selectedLayerNo === bay.layerNo;
            const pct = Math.min(100, Math.round((bay.storedCount / Math.max(1, bay.capacityHint)) * 100));
            const tier = store.getLoadTier(bay.storedCount, bay.capacityHint);
            return `
              <button type="button" class="bay-layer-btn ${isSel ? 'is-selected' : ''}" data-shelf="${u.escapeHtml(bay.shelfNo)}" data-layer="${bay.layerNo}" aria-pressed="${isSel}">
                <span class="bay-layer-top">
                  <span class="bay-layer-label">L${bay.layerNo}</span>
                  <span class="bay-layer-count tabular-nums">${bay.storedCount} 件</span>
                </span>
                <span class="bay-gauge-track" aria-hidden="true"><span class="bay-gauge-fill ${tier}" style="width:${pct}%"></span></span>
              </button>
            `;
          }).join('');
          return `<div class="rack-column"><div class="rack-head"><span class="rack-code">${u.escapeHtml(shelfNo)}</span></div><div class="rack-layers">${layersHtml}</div></div>`;
        }).join('');

        return `
          <section class="zone-block ${isRec ? 'is-recommended' : ''}" aria-label="${meta.label} ${meta.title}">
            <div class="zone-block-head">
              <span class="zone-block-title"><span class="zone-tag">${meta.label}</span><span>${meta.title}</span></span>
              <span class="zone-block-meta tabular-nums">在架 ${zoneStored} 件</span>
            </div>
            <div class="rack-grid">${racksHtml}</div>
          </section>
        `;
      }).join('');

      renderBayTelemetry();
      ui.refreshSpotlights();
    }

    function getFilteredParcels() {
      const q = s.search.trim().toLowerCase();
      return store.parcels
        .filter((p) => {
          if (s.carrier !== 'ALL' && p.carrierName !== s.carrier) return false;
          if (s.statusFilter === 'PENDING_SHELVE' && !(p.parcelStatus === 0 && !p.shelvedTime)) return false;
          if (s.statusFilter === 'DAMAGED' && p.packagingStatus !== 1) return false;
          if (['0', '2', '3'].includes(s.statusFilter) && String(p.parcelStatus) !== s.statusFilter) return false;
          if (s.bayFilter && (p.shelfNo !== s.bayFilter.shelfNo || p.layerNo !== s.bayFilter.layerNo)) return false;
          if (q) {
            const hay = `${p.waybillNo} ${p.pickupCode} ${p.recipientMobile} ${p.carrierName} ${p.parcelId}`.toLowerCase();
            if (!hay.includes(q)) return false;
          }
          return true;
        })
        .sort((a, b) => {
          const dir = s.sortDir === 'asc' ? 1 : -1;
          if (s.sortField === 'status') return (a.parcelStatus - b.parcelStatus) * dir;
          return a.inboundTime.localeCompare(b.inboundTime) * dir;
        });
    }

    function renderLedgerTable() {
      const ps = store.parcels;
      const counts = {
        ALL: ps.length,
        0: ps.filter((p) => p.parcelStatus === 0).length,
        DAMAGED: ps.filter((p) => p.packagingStatus === 1).length,
        2: ps.filter((p) => p.parcelStatus === 2).length,
        3: ps.filter((p) => p.parcelStatus === 3).length
      };

      const filterDefs = [
        { key: 'ALL', label: '全部' },
        { key: '0', label: '在库待取' },
        { key: 'DAMAGED', label: '破损件' },
        { key: '2', label: '已出库' },
        { key: '3', label: '已退回' }
      ];

      document.getElementById('inboundStatusRow').innerHTML = filterDefs.map((f) => `
        <button type="button" class="filter-pill ${s.statusFilter === f.key ? 'is-active' : ''}" data-status-filter="${f.key}">
          ${f.label} <data>${counts[f.key]}</data>
        </button>
      `).join('');

      const chip = document.getElementById('activeBayFilterChip');
      if (s.bayFilter) {
        chip.hidden = false;
        document.getElementById('activeBayFilterText').textContent = `库位 ${s.bayFilter.shelfNo}-L${s.bayFilter.layerNo}`;
      } else {
        chip.hidden = true;
      }

      const filtered = getFilteredParcels();
      document.getElementById('ledgerTotalCount').textContent = String(filtered.length);
      const PAGE_SIZE = 8;
      const totalPages = Math.max(1, Math.ceil(filtered.length / PAGE_SIZE));
      if (s.page > totalPages) s.page = totalPages;
      const start = (s.page - 1) * PAGE_SIZE;
      const rows = filtered.slice(start, start + PAGE_SIZE);

      const tbody = document.getElementById('inboundTableBody');
      const emptyEl = document.getElementById('inboundEmptyState');
      if (!rows.length) {
        tbody.innerHTML = '';
        emptyEl.hidden = false;
        document.getElementById('inboundPaginationInfo').textContent = '显示 0 条记录';
        document.getElementById('inboundPaginationControls').innerHTML = '';
        return;
      }
      emptyEl.hidden = true;

      tbody.innerHTML = rows.map((p) => {
        const condBadge = p.packagingStatus === 1
          ? '<span class="status-badge is-hazard">外包装破损</span>'
          : '<span class="status-badge is-intact">完好</span>';

        let statusBadge = `<span class="status-badge is-instock">在库待取</span>`;
        if (p.parcelStatus === 0 && !p.isOccupying) {
          statusBadge = '<span class="status-badge is-verify">在库 · 超期堆</span>';
        } else if (p.parcelStatus === 2) {
          statusBadge = '<span class="status-badge is-dispatched">已出库</span>';
        } else if (p.parcelStatus === 3) {
          statusBadge = '<span class="status-badge is-returned">已退回</span>';
        }

        return `
          <tr>
            <td><button type="button" class="pickup-code-link" data-action="detail" data-id="${u.escapeHtml(p.parcelId)}">${u.escapeHtml(p.pickupCode)}</button></td>
            <td><div class="cell-stack"><span class="mono">${u.escapeHtml(p.waybillNo)}</span><span class="cell-sub">${u.renderCarrierHtml(p.carrierName)}</span></div></td>
            <td class="mono">${u.escapeHtml(p.recipientMobile)}</td>
            <td><div class="cell-stack"><span class="mono">${u.escapeHtml(store.getParcelLocationText(p))}</span><span class="cell-sub">${u.escapeHtml(p.sizeCategory)}</span></div></td>
            <td>${condBadge}</td>
            <td class="mono">${u.escapeHtml(p.inboundTime.slice(0, 16))}</td>
            <td>${statusBadge}</td>
            <td class="col-actions">
              <div class="row-actions">
                <button type="button" class="table-action-btn" data-action="detail" data-id="${u.escapeHtml(p.parcelId)}">详情</button>
                <button type="button" class="table-action-btn" data-action="reprint" data-id="${u.escapeHtml(p.parcelId)}">打印标签</button>
              </div>
            </td>
          </tr>
        `;
      }).join('');

      document.getElementById('inboundPaginationInfo').textContent = `显示第 ${start + 1}–${start + rows.length} 条，共 ${filtered.length} 条`;
      const btns = [`<button type="button" class="page-btn" data-page="${s.page - 1}" ${s.page === 1 ? 'disabled' : ''}>上一页</button>`];
      for (let i = 1; i <= totalPages; i += 1) {
        btns.push(`<button type="button" class="page-btn ${i === s.page ? 'is-current' : ''}" data-page="${i}">${i}</button>`);
      }
      btns.push(`<button type="button" class="page-btn" data-page="${s.page + 1}" ${s.page === totalPages ? 'disabled' : ''}>下一页</button>`);
      document.getElementById('inboundPaginationControls').innerHTML = btns.join('');
    }

    function submitInbound(shelveImmediately) {
      clearErrors();
      const res = store.createInboundParcel({
        waybillNo: waybillEl.value,
        carrierName: carrierHiddenEl.value,
        recipientMobile: mobileEl.value,
        sizeCategory: s.selectedSize,
        packagingStatus: s.selectedCondition,
        shelfNo: s.selectedShelfNo,
        layerNo: s.selectedLayerNo,
        photoRef: s.selectedCondition === 1 ? s.damagePhotoDataUrl : null,
        shelveImmediately
      });

      if (!res.ok) {
        if (res.message.includes('单号')) {
          waybillEl.setAttribute('aria-invalid', 'true');
          waybillErrEl.textContent = res.message;
          waybillErrEl.hidden = false;
        } else if (res.message.includes('快递公司')) {
          document.getElementById('carrierTrigger').setAttribute('aria-invalid', 'true');
          carrierErrEl.textContent = res.message;
          carrierErrEl.hidden = false;
        } else if (res.message.includes('手机')) {
          mobileEl.setAttribute('aria-invalid', 'true');
          mobileErrEl.textContent = res.message;
          mobileErrEl.hidden = false;
        } else if (res.message.includes('照片')) {
          photoErrEl.textContent = res.message;
          photoErrEl.hidden = false;
        } else {
          shelfErrEl.textContent = res.message;
          shelfErrEl.hidden = false;
        }
        ui.showToast(res.message, 'error');
        return;
      }

      const p = res.parcel;
      ui.showToast(
        `入库并上架成功，取件码 ${p.pickupCode}，已推送通知至 ${u.maskMobile(p.recipientMobile)}`,
        'success'
      );
      s.draftWaybill = '';
      s.draftMobile = '';
      s.damagePhotoDataUrl = null;
      s.selectedCondition = 0;
      s.page = 1;
      renderInboundView(container);
    }

    // Bind events
    document.getElementById('inboundForm').addEventListener('submit', (e) => {
      e.preventDefault();
      submitInbound(true);
    });

    waybillEl.addEventListener('input', () => {
      s.draftWaybill = waybillEl.value;
      clearErrors();
      updateStickerPreview();
    });
    mobileEl.addEventListener('input', () => {
      s.draftMobile = mobileEl.value;
      clearErrors();
      updateStickerPreview();
    });

    container.querySelectorAll('[data-size]').forEach((btn) => {
      btn.addEventListener('click', () => {
        s.selectedSize = btn.dataset.size;
        const rec = store.recommendBayForSize(s.selectedSize);
        if (rec) {
          s.selectedShelfNo = rec.shelfNo;
          s.selectedLayerNo = rec.layerNo;
        }
        container.querySelectorAll('[data-size]').forEach((b) => b.classList.toggle('is-selected', b === btn));
        renderShelfMatrix();
        updateStickerPreview();
      });
    });

    container.querySelectorAll('[data-condition]').forEach((btn) => {
      btn.addEventListener('click', () => {
        s.selectedCondition = Number(btn.dataset.condition);
        container.querySelectorAll('[data-condition]').forEach((b) => b.classList.toggle('is-selected', b === btn));
        document.getElementById('damageEvidencePanel').hidden = s.selectedCondition !== 1;
        updateStickerPreview();
      });
    });

    document.getElementById('damagePhotoInput').addEventListener('change', (e) => {
      const file = e.target.files?.[0];
      if (!file) return;
      const reader = new FileReader();
      reader.onload = () => {
        s.damagePhotoDataUrl = String(reader.result);
        document.getElementById('damageUploadImg').src = s.damagePhotoDataUrl;
        document.getElementById('damageUploadImg').hidden = false;
        document.getElementById('damageFallbackSvg').style.display = 'none';
        document.getElementById('damagePhotoStatus').textContent = `已上传：${file.name}`;
        photoErrEl.hidden = true;
      };
      reader.readAsDataURL(file);
    });

    document.getElementById('useSamplePhotoBtn').addEventListener('click', () => {
      if (store.state.sampleImageAvailable) {
        s.damagePhotoDataUrl = 'assets/images/sample-parcel-inspection.png';
        document.getElementById('damageUploadImg').src = s.damagePhotoDataUrl;
        document.getElementById('damageUploadImg').hidden = false;
        document.getElementById('damageFallbackSvg').style.display = 'none';
      } else {
        s.damagePhotoDataUrl = 'sample:inspection';
      }
      document.getElementById('damagePhotoStatus').textContent = '已关联验视台照片（BENCH-CAM 01）';
      photoErrEl.hidden = true;
      ui.showToast('已关联验视台破损照片存档', 'info');
    });

    document.getElementById('autoRecommendBtn').addEventListener('click', () => {
      const rec = store.recommendBayForSize(s.selectedSize);
      if (rec) {
        s.selectedShelfNo = rec.shelfNo;
        s.selectedLayerNo = rec.layerNo;
        renderShelfMatrix();
        updateStickerPreview();
        ui.showToast(`已推荐空闲库位：${rec.shelfNo} 第 ${rec.layerNo} 层`, 'info');
      }
    });

    document.getElementById('printPreviewBtn').addEventListener('click', () => {
      const suffix = String(store.state.nextSuffix).padStart(4, '0');
      ui.openPrintModal('pickupTag', {
        pickupCode: `${s.selectedShelfNo}-${s.selectedLayerNo}-${suffix}`,
        sizeCategory: s.selectedSize,
        packagingStatus: s.selectedCondition,
        carrierName: carrierHiddenEl.value || '顺丰速运',
        waybillNo: waybillEl.value.trim() || '待录入单号',
        recipientMobile: mobileEl.value.trim(),
        inboundTime: u.formatShortTime()
      });
    });

    document.getElementById('misrouteBtn').addEventListener('click', () => {
      s.draftWaybill = '';
      s.draftMobile = '';
      waybillEl.value = '';
      mobileEl.value = '';
      clearErrors();
      updateStickerPreview();
      ui.showToast('该包裹不属于本站，已退回快递员（未入库建档）', 'info');
    });

    container.querySelectorAll('[data-zone-filter]').forEach((btn) => {
      btn.addEventListener('click', () => {
        s.zoneFilter = btn.dataset.zoneFilter;
        container.querySelectorAll('[data-zone-filter]').forEach((b) => b.classList.toggle('is-selected', b === btn));
        renderShelfMatrix();
      });
    });

    document.getElementById('shelfMatrixContainer').addEventListener('click', (e) => {
      const btn = e.target.closest('.bay-layer-btn');
      if (!btn) return;
      s.selectedShelfNo = btn.dataset.shelf;
      s.selectedLayerNo = Number(btn.dataset.layer);
      renderShelfMatrix();
      updateStickerPreview();
    });

    document.getElementById('filterByBayBtn').addEventListener('click', () => {
      if (s.bayFilter && s.bayFilter.shelfNo === s.selectedShelfNo && s.bayFilter.layerNo === s.selectedLayerNo) {
        s.bayFilter = null;
      } else {
        s.bayFilter = { shelfNo: s.selectedShelfNo, layerNo: s.selectedLayerNo };
      }
      s.page = 1;
      renderBayTelemetry();
      renderLedgerTable();
    });

    document.getElementById('clearBayFilterBtn').addEventListener('click', () => {
      s.bayFilter = null;
      s.page = 1;
      renderBayTelemetry();
      renderLedgerTable();
    });

    document.getElementById('inboundSearchInput').addEventListener('input', (e) => {
      s.search = e.target.value;
      s.page = 1;
      renderLedgerTable();
    });

    document.getElementById('inboundStatusRow').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-status-filter]');
      if (!btn) return;
      s.statusFilter = btn.dataset.statusFilter;
      s.page = 1;
      renderLedgerTable();
    });

    document.getElementById('sortTimeBtn').addEventListener('click', () => {
      s.sortDir = s.sortField === 'inboundTime' && s.sortDir === 'desc' ? 'asc' : 'desc';
      s.sortField = 'inboundTime';
      renderInboundView(container);
    });

    document.getElementById('sortStatusBtn').addEventListener('click', () => {
      s.sortDir = s.sortField === 'status' && s.sortDir === 'asc' ? 'desc' : 'asc';
      s.sortField = 'status';
      renderInboundView(container);
    });

    document.getElementById('resetInboundFilterBtn').addEventListener('click', () => {
      s.search = '';
      s.carrier = 'ALL';
      s.statusFilter = 'ALL';
      s.bayFilter = null;
      s.page = 1;
      document.getElementById('inboundSearchInput').value = '';
      tableCarrierApi.setValue('ALL', false);
      renderBayTelemetry();
      renderLedgerTable();
    });

    document.getElementById('inboundTableBody').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-action]');
      if (!btn) return;
      const id = btn.dataset.id;
      const action = btn.dataset.action;
      if (action === 'detail') {
        ui.openParcelDrawer(id);
      } else if (action === 'reprint') {
        const p = store.parcels.find((x) => x.parcelId === id);
        if (p) ui.openPrintModal('pickupTag', p);
      } else if (action === 'shelve') {
        const res = store.confirmShelveParcel(id);
        if (res.ok) {
          ui.showToast(`包裹 ${res.parcel.pickupCode} 已确认上架并计入货架数量`, 'success');
          renderInboundView(container);
        } else {
          ui.showToast(res.message, 'error');
        }
      }
    });

    document.getElementById('inboundPaginationControls').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-page]');
      if (!btn || btn.disabled) return;
      s.page = Number(btn.dataset.page);
      renderLedgerTable();
    });

    if (s.draftCarrier) inboundCarrierApi.setValue(s.draftCarrier, false);
    renderShelfMatrix();
    updateStickerPreview();
    renderLedgerTable();
    ui.probeSlotImages(container);
  }

  // ========================================================================
  // 2. View: #outbound — 出库总览（漏扫补登 + 自助出库机监控）
  // ========================================================================

  function renderOutboundView(container) {
    const store = HduApp.store;
    const u = HduApp.util;
    const ui = HduApp.ui;
    const s = opsUi.outbound;

    const inStockCandidates = store.parcels.filter((p) => p.parcelStatus === 0 && p.shelvedTime);
    if (!s.selectedParcelId || !inStockCandidates.some((p) => p.parcelId === s.selectedParcelId)) {
      const preferred = inStockCandidates.find((p) => !p.refusalRequestedAt) || inStockCandidates[0];
      s.selectedParcelId = preferred ? preferred.parcelId : '';
    }
    const activeParcel = inStockCandidates.find((p) => p.parcelId === s.selectedParcelId) || null;

    const totalPicked = store.pickupRecords.length;
    const kioskCount = store.pickupRecords.filter((r) => r.pickupMethod === 0).length;
    const suppCount = store.pickupRecords.filter((r) => r.pickupMethod === 3).length;

    ui.setBanner('出库总览', [
      { label: '累计出库', value: totalPicked, unit: '件' },
      { label: '自助扫码', value: kioskCount, unit: '件' },
      { label: '后台补登', value: suppCount, unit: '件' }
    ]);

    const kioskRecords = store.pickupRecords
      .filter((r) => r.pickupMethod === 0)
      .slice(0, 4);

    container.innerHTML = `
      <section class="workbench-grid" aria-label="漏扫补登与自助出库核验">
        <!-- Left (5fr): Missed-Scan Verification & Supplementary Pickup -->
        <article class="sheet" data-reveal style="--reveal-index: 0">
          <div class="sheet-header">
            <h2>漏扫核实与补登出库</h2>
          </div>

          <div class="field-group" style="margin-bottom: 12px;">
            <label class="field-label" for="outboundCandidateSelect">选择待核实包裹（在库已上架）</label>
            <select id="outboundCandidateSelect" class="input-ctrl mono">
              ${inStockCandidates.map((p) => `
                <option value="${u.escapeHtml(p.parcelId)}" ${p.parcelId === s.selectedParcelId ? 'selected' : ''}>
                  ${u.escapeHtml(p.pickupCode)} · ${u.escapeHtml(p.carrierName)} · ${u.escapeHtml(p.recipientMobile)} ${p.refusalRequestedAt ? '[待退件]' : (!p.isOccupying ? '[超期堆]' : '')}
                </option>
              `).join('')}
            </select>
          </div>

          ${activeParcel ? `
            <div class="info-card-panel">
              <div class="info-card-top">
                <span class="drawer-code-big mono">${u.escapeHtml(activeParcel.pickupCode)}</span>
                <span class="status-badge ${activeParcel.refusalRequestedAt ? 'is-hazard' : (activeParcel.isOccupying ? 'is-instock' : 'is-verify')}">
                  ${activeParcel.refusalRequestedAt ? '已申请拒收 · 禁止出库' : (activeParcel.isOccupying ? '在架待取' : '超期堆 · 可出库')}
                </span>
              </div>
              <dl class="spec-grid compact-spec">
                <div class="spec-item"><dt>快递单号</dt><dd class="mono">${u.escapeHtml(activeParcel.waybillNo)}</dd></div>
                <div class="spec-item"><dt>快递公司</dt><dd>${u.renderCarrierHtml(activeParcel.carrierName)}</dd></div>
                <div class="spec-item"><dt>收件人手机号</dt><dd class="mono">${u.escapeHtml(activeParcel.recipientMobile)}</dd></div>
                <div class="spec-item"><dt>当前物理位置</dt><dd>${u.escapeHtml(store.getParcelLocationText(activeParcel))}</dd></div>
              </dl>
              <p class="rule-hint-line">
                ${activeParcel.isOccupying
                  ? '补登成功后将写入出库记录、释放取件码，并将原货架层存放数量减 1。'
                  : '该包裹已移入超期包裹堆，本次补登出库不再重复扣减原货架层件数。'}
              </p>
            </div>
          ` : '<p class="empty-desc">当前无待核实包裹</p>'}

          <form id="suppPickupForm" class="inbound-form" style="margin-top: 14px;" novalidate>
            <div class="form-row-2">
              <div class="field-group">
                <label class="field-label" for="suppPickerMobile">实际取件人手机号（选填）</label>
                <input id="suppPickerMobile" class="input-ctrl mono" type="tel" maxlength="11" placeholder="未知可留空" autocomplete="off" />
              </div>
              <div class="field-group">
                <span class="field-label">取件人关系</span>
                <div class="segmented-group" id="suppRelationGroup" role="radiogroup">
                  <button type="button" class="seg-btn is-selected" data-rel="">未知</button>
                  <button type="button" class="seg-btn" data-rel="0">本人</button>
                  <button type="button" class="seg-btn" data-rel="1">非本人</button>
                </div>
              </div>
            </div>

            <div class="form-actions">
              <button id="confirmSuppPickupBtn" class="btn btn-primary btn-block" type="submit" data-magnetic ${!activeParcel || activeParcel.refusalRequestedAt ? 'disabled' : ''}>
                确认包裹已取走 · 补登出库
              </button>
              <div class="form-secondary-actions">
                <button id="keepWaitingBtn" class="btn btn-outline" type="button" data-magnetic ${!activeParcel ? 'disabled' : ''}>仍在架 · 继续待取</button>
                <button id="turnToExceptionBtn" class="btn btn-outline btn-danger-ghost" type="button" data-magnetic ${!activeParcel ? 'disabled' : ''}>去向不明 · 转异常</button>
              </div>
            </div>
          </form>
        </article>

        <!-- Right (7fr): Self-Service Kiosk Live Log & Captured Evidence -->
        <article class="matrix-tray" data-reveal style="--reveal-index: 1" aria-label="自助出库机核验流">
          <div class="matrix-core" data-spotlight-core>
            <img class="matrix-bg-img" data-slot="assets/images/bg-drafting-texture.png" alt="" hidden />
            <span class="reg-mark reg-tl" aria-hidden="true">+</span>
            <span class="reg-mark reg-tr" aria-hidden="true">+</span>
            <span class="reg-mark reg-bl" aria-hidden="true">+</span>
            <span class="reg-mark reg-br" aria-hidden="true">+</span>

            <div class="matrix-header">
              <h2>自助出库机核验记录</h2>
              <span class="ledger-count-pill mono">KIOSK-01 / KIOSK-02</span>
            </div>

            <div class="kiosk-feed-grid spotlight-grid">
              ${kioskRecords.map((rec) => {
                const p = store.parcels.find((item) => item.parcelId === rec.parcelId);
                if (!p) return '';
                return `
                  <article class="kiosk-card">
                    <div class="kiosk-card-head">
                      <span class="telemetry-badge mono">${u.escapeHtml(rec.kioskCode || 'KIOSK')}</span>
                      <span class="status-badge ${rec.pickerRelation === 1 ? 'is-verify' : 'is-dispatched'}">${rec.pickerRelation === 1 ? '非本人代取' : '本人自取'}</span>
                    </div>
                    <div class="kiosk-cam-thumb">
                      <svg viewBox="0 0 240 88" fill="none" aria-hidden="true">
                        <rect width="240" height="88" fill="#1E242B" />
                        <path d="M0 22H240M0 44H240M0 66H240M60 0V88M120 0V88M180 0V88" stroke="#323C47" stroke-width="0.6" />
                        <rect x="68" y="18" width="104" height="52" rx="3" fill="#C4A076" stroke="#14181C" />
                        <rect x="128" y="26" width="34" height="18" rx="1" fill="#FFFFFF" />
                        <line x1="132" y1="32" x2="158" y2="32" stroke="#181C20" stroke-width="1.6" />
                        <line x1="132" y1="38" x2="150" y2="38" stroke="#C83E17" stroke-width="1.6" />
                        <text x="8" y="80" fill="#B8C2CC" font-family="IBM Plex Mono, monospace" font-size="8">${u.escapeHtml(rec.photoRef || 'KIOSK-CAP')}</text>
                      </svg>
                    </div>
                    <div class="kiosk-card-body">
                      <div class="kiosk-code-row">
                        <strong class="mono">${u.escapeHtml(p.pickupCode)}</strong>
                        ${u.renderCarrierHtml(p.carrierName)}
                      </div>
                      <div class="kiosk-meta-row mono">
                        <span>取件人 ${u.escapeHtml(u.maskMobile(rec.pickerMobile))}</span>
                        <span>${u.escapeHtml(rec.registerTime.slice(5, 16))}</span>
                      </div>
                    </div>
                  </article>
                `;
              }).join('')}
            </div>

            <div class="bay-telemetry-bar">
              <div class="bay-telemetry-left">
                <span class="telemetry-badge mono">自助核验</span>
                <span class="bay-telemetry-text">自助出库实时留存核验照片，异常漏扫可在左侧快速补登</span>
              </div>
            </div>
          </div>
        </article>
      </section>

      <!-- Outbound Ledger Table -->
      <section class="sheet panel-ledger" data-reveal style="--reveal-index: 0" aria-label="出库记录台账">
        <div class="ledger-head">
          <div class="ledger-title-group">
            <h2>出库记录台账</h2>
            <span class="ledger-count-pill tabular-nums">共 <strong id="outboundCount">0</strong> 条</span>
          </div>
          <div class="ledger-controls">
            <div class="search-box">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="11" cy="11" r="8" /><line x1="21" y1="21" x2="16.65" y2="16.65" /></svg>
              <input id="outboundSearchInput" class="search-input" type="search" placeholder="取件码 / 单号 / 取件人手机" value="${u.escapeHtml(s.search)}" />
            </div>
            <div class="carrier-select filter-carrier-select">
              <button type="button" id="outboundCarrierTrigger" class="carrier-select-trigger input-ctrl filter-select" aria-haspopup="listbox" aria-expanded="false">
                <span class="carrier-trigger-content">全部快递公司</span>
                <svg class="select-chevron" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="6 9 12 15 18 9" /></svg>
              </button>
              <ul id="outboundCarrierListbox" class="carrier-dropdown" role="listbox" hidden></ul>
            </div>
          </div>
        </div>

        <div class="status-filter-row" id="outboundMethodRow">
          <button type="button" class="filter-pill ${s.methodFilter === 'ALL' ? 'is-active' : ''}" data-method="ALL">全部出库</button>
          <button type="button" class="filter-pill ${s.methodFilter === '0' ? 'is-active' : ''}" data-method="0">自助机扫码</button>
          <button type="button" class="filter-pill ${s.methodFilter === '3' ? 'is-active' : ''}" data-method="3">后台补登</button>
        </div>

        <div class="table-wrap">
          <table class="ledger-table">
            <thead>
              <tr>
                <th>出库编号</th>
                <th>取件码</th>
                <th>快递单号 / 快递公司</th>
                <th>出库方式</th>
                <th>取件人关系</th>
                <th>经办人 / 自助机</th>
                <th>出库登记时间</th>
                <th class="col-actions">操作</th>
              </tr>
            </thead>
            <tbody id="outboundTableBody"></tbody>
          </table>
        </div>
      </section>
    `;

    let chosenRel = '';
    document.getElementById('suppRelationGroup').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-rel]');
      if (!btn) return;
      chosenRel = btn.dataset.rel;
      document.querySelectorAll('#suppRelationGroup [data-rel]').forEach((b) => b.classList.toggle('is-selected', b === btn));
    });

    document.getElementById('outboundCandidateSelect').addEventListener('change', (e) => {
      s.selectedParcelId = e.target.value;
      renderOutboundView(container);
    });

    document.getElementById('suppPickupForm').addEventListener('submit', (e) => {
      e.preventDefault();
      if (!activeParcel) return;
      const pickerMobile = document.getElementById('suppPickerMobile').value.trim();
      const rel = chosenRel === '' ? null : Number(chosenRel);
      const res = store.registerSupplementaryPickup(activeParcel.parcelId, { pickerMobile, relation: rel });
      if (!res.ok) {
        ui.showToast(res.message, 'error');
        return;
      }
      ui.showToast(`已完成补登出库（${activeParcel.pickupCode}），释放原取件码并通知收件人`, 'success');
      renderOutboundView(container);
    });

    document.getElementById('keepWaitingBtn').addEventListener('click', () => {
      if (!activeParcel) return;
      ui.showToast(`包裹 ${activeParcel.pickupCode} 仍在架，维持「在库待取」状态`, 'info');
    });

    document.getElementById('turnToExceptionBtn').addEventListener('click', () => {
      if (!activeParcel) return;
      HduApp.navigate('exception', { presetParcelId: activeParcel.parcelId, presetType: 3 });
    });

    ui.createCarrierDropdown({
      triggerEl: document.getElementById('outboundCarrierTrigger'),
      listboxEl: document.getElementById('outboundCarrierListbox'),
      options: [
        { value: 'ALL', label: '全部快递公司', icon: null },
        ...store.CARRIER_NAMES.map((name) => ({ value: name, label: name, icon: store.CARRIER_ICONS[name] }))
      ],
      initialValue: s.carrier,
      placeholder: '全部快递公司',
      onSelect: (val) => {
        s.carrier = val;
        renderOutboundTable();
      }
    });

    document.getElementById('outboundSearchInput').addEventListener('input', (e) => {
      s.search = e.target.value;
      renderOutboundTable();
    });

    document.getElementById('outboundMethodRow').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-method]');
      if (!btn) return;
      s.methodFilter = btn.dataset.method;
      document.querySelectorAll('#outboundMethodRow [data-method]').forEach((b) => b.classList.toggle('is-active', b === btn));
      renderOutboundTable();
    });

    function renderOutboundTable() {
      const q = s.search.trim().toLowerCase();
      const rows = store.pickupRecords.filter((r) => {
        const p = store.parcels.find((item) => item.parcelId === r.parcelId);
        if (!p) return false;
        if (s.methodFilter !== 'ALL' && String(r.pickupMethod) !== s.methodFilter) return false;
        if (s.carrier !== 'ALL' && p.carrierName !== s.carrier) return false;
        if (q) {
          const hay = `${p.pickupCode} ${p.waybillNo} ${p.carrierName} ${r.pickerMobile || ''}`.toLowerCase();
          if (!hay.includes(q)) return false;
        }
        return true;
      });
      document.getElementById('outboundCount').textContent = String(rows.length);

      document.getElementById('outboundTableBody').innerHTML = rows.map((r) => {
        const p = store.parcels.find((item) => item.parcelId === r.parcelId);
        const op = r.operId ? store.operators.find((o) => o.operId === r.operId) : null;
        const methodBadge = r.pickupMethod === 0
          ? '<span class="status-badge is-dispatched">自助机扫码</span>'
          : '<span class="status-badge is-instock">后台补登</span>';
        const relText = r.pickerRelation === 0 ? '本人' : (r.pickerRelation === 1 ? '非本人' : '未确定');
        const handlerText = r.pickupMethod === 0 ? (r.kioskCode || '自助机') : (op ? `${op.operName} (${op.operId})` : r.operId);
        return `
          <tr>
            <td class="mono">#${r.pickupId}</td>
            <td><button type="button" class="pickup-code-link" data-parcel="${u.escapeHtml(p.parcelId)}">${u.escapeHtml(p.pickupCode)}</button></td>
            <td><div class="cell-stack"><span class="mono">${u.escapeHtml(p.waybillNo)}</span><span class="cell-sub">${u.renderCarrierHtml(p.carrierName)}</span></div></td>
            <td>${methodBadge}</td>
            <td>${relText}${r.pickerMobile ? ` · <span class="mono">${u.escapeHtml(u.maskMobile(r.pickerMobile))}</span>` : ''}</td>
            <td class="mono">${u.escapeHtml(handlerText)}</td>
            <td class="mono">${u.escapeHtml(r.registerTime)}</td>
            <td class="col-actions"><button type="button" class="table-action-btn" data-parcel="${u.escapeHtml(p.parcelId)}">详情</button></td>
          </tr>
        `;
      }).join('');
    }

    document.getElementById('outboundTableBody').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-parcel]');
      if (btn) ui.openParcelDrawer(btn.dataset.parcel);
    });

    renderOutboundTable();
    ui.probeSlotImages(container);
  }

  // ========================================================================
  // 3. View: #retention — 滞留与超期
  // ========================================================================

  function renderRetentionView(container) {
    const store = HduApp.store;
    const u = HduApp.util;
    const ui = HduApp.ui;
    const s = opsUi.retention;

    const remindDue = store.parcels.filter((p) => store.isParcelReminderDue(p));
    const remindedWaiting = store.parcels.filter((p) => p.parcelStatus === 0 && p.remindedAt && !store.isParcelExpired(p) && !p.refusalRequestedAt);
    const overdueOnShelf = store.parcels.filter((p) => store.isParcelExpired(p) && p.isOccupying && p.shelvedTime);
    const overdueInPile = store.parcels.filter((p) => store.isParcelExpired(p) && !p.isOccupying && p.parcelStatus === 0);

    ui.setBanner('滞留与超期', [
      { label: '待发提醒', value: remindDue.length, unit: '件' },
      { label: '超期未移架', value: overdueOnShelf.length, unit: '件' },
      { label: '超期堆在库', value: overdueInPile.length, unit: '件' }
    ]);

    const zoneBreakdown = ['S', 'M', 'L'].map((z) => {
      const zParcels = store.parcels.filter((p) => p.parcelStatus === 0 && store.getZoneOfShelf(p.shelfNo) === z);
      return {
        zone: z,
        label: store.ZONE_META[z].label,
        title: store.ZONE_META[z].title,
        remindDue: zParcels.filter((p) => store.isParcelReminderDue(p)).length,
        overdueShelf: zParcels.filter((p) => store.isParcelExpired(p) && p.isOccupying).length,
        overduePile: zParcels.filter((p) => store.isParcelExpired(p) && !p.isOccupying).length
      };
    });

    container.innerHTML = `
      <section class="workbench-grid" aria-label="滞留提醒与超期移架调度">
        <article class="sheet" data-reveal style="--reveal-index: 0">
          <div class="sheet-header">
            <h2>滞留与超期调度</h2>
          </div>

          <div class="dispatch-step-list">
            <div class="step-action-card">
              <div class="step-card-head">
                <span class="step-title">滞留提醒（满 5 天）</span>
                <span class="status-badge ${remindDue.length ? 'is-verify' : 'is-intact'}">${remindDue.length} 件待发</span>
              </div>
              <button id="batchSendRemindBtn" class="btn btn-primary btn-block" type="button" data-magnetic ${remindDue.length === 0 ? 'disabled' : ''}>
                发送滞留提醒短信（${remindDue.length} 件）
              </button>
            </div>

            <div class="step-action-card">
              <div class="step-card-head">
                <span class="step-title">超期移架（满 7 天）</span>
                <span class="status-badge ${overdueOnShelf.length ? 'is-hazard' : 'is-intact'}">${overdueOnShelf.length} 件待移</span>
              </div>
              <button id="batchMoveOverdueBtn" class="btn btn-outline btn-block" type="button" data-magnetic ${overdueOnShelf.length === 0 ? 'disabled' : ''}>
                批量移入超期包裹堆（${overdueOnShelf.length} 件）
              </button>
            </div>
          </div>
        </article>

        <article class="matrix-tray" data-reveal style="--reveal-index: 1" aria-label="各区滞留态势图">
          <div class="matrix-core" data-spotlight-core>
            <img class="matrix-bg-img" data-slot="assets/images/bg-drafting-texture.png" alt="" hidden />
            <span class="reg-mark reg-tl" aria-hidden="true">+</span>
            <span class="reg-mark reg-tr" aria-hidden="true">+</span>
            <span class="reg-mark reg-bl" aria-hidden="true">+</span>
            <span class="reg-mark reg-br" aria-hidden="true">+</span>

            <div class="matrix-header">
              <h2>各区滞留与超期分布</h2>
            </div>

            <div class="retention-zone-grid spotlight-grid">
              ${zoneBreakdown.map((zb) => `
                <div class="retention-zone-card">
                  <div class="zone-block-title"><span class="zone-tag">${zb.label}</span><span>${zb.title}</span></div>
                  <div class="zone-stat-rows">
                    <div class="zone-stat-item"><span>待提醒短信</span><strong class="mono">${zb.remindDue} 件</strong></div>
                    <div class="zone-stat-item"><span>超期占架中</span><strong class="mono is-hazard-ink">${zb.overdueShelf} 件</strong></div>
                    <div class="zone-stat-item"><span>超期堆在库</span><strong class="mono">${zb.overduePile} 件</strong></div>
                  </div>
                </div>
              `).join('')}

              <div class="retention-zone-card is-pile-card">
                <div class="zone-block-title"><span class="zone-tag">超期区</span><span>超期包裹堆（免盘点）</span></div>
                <div class="pile-list-mini">
                  ${overdueInPile.length ? overdueInPile.slice(0, 4).map((p) => `
                    <div class="pile-mini-row">
                      <span class="mono">${u.escapeHtml(p.pickupCode)}</span>
                      ${u.renderCarrierHtml(p.carrierName)}
                    </div>
                  `).join('') : '<span class="rule-hint-line">当前超期堆无在库包裹</span>'}
                </div>
              </div>
            </div>

            <div class="bay-telemetry-bar">
              <div class="bay-telemetry-left">
                <span class="telemetry-badge mono">超期区</span>
                <span class="bay-telemetry-text">移入超期堆后仍维持在库待取，可正常出库</span>
              </div>
            </div>
          </div>
        </article>
      </section>

      <section class="sheet panel-ledger" data-reveal style="--reveal-index: 0" aria-label="滞留超期台账">
        <div class="ledger-head">
          <div class="ledger-title-group">
            <h2>滞留与超期监控台账</h2>
            <span class="ledger-count-pill tabular-nums">共 <strong id="retentionCount">0</strong> 条</span>
          </div>
          <div class="ledger-controls">
            <div class="search-box">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="11" cy="11" r="8" /><line x1="21" y1="21" x2="16.65" y2="16.65" /></svg>
              <input id="retentionSearchInput" class="search-input" type="search" placeholder="取件码 / 单号 / 手机" value="${u.escapeHtml(s.search)}" />
            </div>
            <div class="carrier-select filter-carrier-select">
              <button type="button" id="retentionCarrierTrigger" class="carrier-select-trigger input-ctrl filter-select" aria-haspopup="listbox" aria-expanded="false">
                <span class="carrier-trigger-content">全部快递公司</span>
                <svg class="select-chevron" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="6 9 12 15 18 9" /></svg>
              </button>
              <ul id="retentionCarrierListbox" class="carrier-dropdown" role="listbox" hidden></ul>
            </div>
          </div>
        </div>

        <div class="status-filter-row" id="retentionTabRow">
          <button type="button" class="filter-pill ${s.tab === 'ATTENTION' ? 'is-active' : ''}" data-rtab="ATTENTION">全部待处理 <data>${remindDue.length + remindedWaiting.length + overdueOnShelf.length + overdueInPile.length}</data></button>
          <button type="button" class="filter-pill ${s.tab === 'REMIND_DUE' ? 'is-active' : ''}" data-rtab="REMIND_DUE">待发提醒 <data>${remindDue.length}</data></button>
          <button type="button" class="filter-pill ${s.tab === 'REMINDED' ? 'is-active' : ''}" data-rtab="REMINDED">已提醒待取 <data>${remindedWaiting.length}</data></button>
          <button type="button" class="filter-pill ${s.tab === 'OVERDUE_SHELF' ? 'is-active' : ''}" data-rtab="OVERDUE_SHELF">超期未移架 <data>${overdueOnShelf.length}</data></button>
          <button type="button" class="filter-pill ${s.tab === 'OVERDUE_PILE' ? 'is-active' : ''}" data-rtab="OVERDUE_PILE">超期堆在库 <data>${overdueInPile.length}</data></button>
        </div>

        <div class="table-wrap">
          <table class="ledger-table">
            <thead>
              <tr>
                <th>取件码</th>
                <th>快递单号 / 快递公司</th>
                <th>收件人手机号</th>
                <th>存放位置</th>
                <th>提醒时点 / 短信状态</th>
                <th>超期截止时间</th>
                <th>当前阶段</th>
                <th class="col-actions">操作</th>
              </tr>
            </thead>
            <tbody id="retentionTableBody"></tbody>
          </table>
        </div>
      </section>
    `;

    document.getElementById('batchSendRemindBtn').addEventListener('click', () => {
      const res = store.batchSendRetentionReminders();
      ui.showToast(`已向 ${res.count} 位收件人发送滞留提醒短信并记录发出时间`, 'success');
      renderRetentionView(container);
    });

    document.getElementById('batchMoveOverdueBtn').addEventListener('click', () => {
      const res = store.batchMoveExpiredToOverdue();
      ui.showToast(`已将 ${res.count} 件超期包裹移入超期包裹堆并释放对应货架占用`, 'success');
      renderRetentionView(container);
    });

    ui.createCarrierDropdown({
      triggerEl: document.getElementById('retentionCarrierTrigger'),
      listboxEl: document.getElementById('retentionCarrierListbox'),
      options: [
        { value: 'ALL', label: '全部快递公司', icon: null },
        ...store.CARRIER_NAMES.map((name) => ({ value: name, label: name, icon: store.CARRIER_ICONS[name] }))
      ],
      initialValue: s.carrier,
      placeholder: '全部快递公司',
      onSelect: (val) => {
        s.carrier = val;
        renderRetentionTable();
      }
    });

    document.getElementById('retentionSearchInput').addEventListener('input', (e) => {
      s.search = e.target.value;
      renderRetentionTable();
    });

    document.getElementById('retentionTabRow').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-rtab]');
      if (!btn) return;
      s.tab = btn.dataset.rtab;
      document.querySelectorAll('#retentionTabRow [data-rtab]').forEach((b) => b.classList.toggle('is-active', b === btn));
      renderRetentionTable();
    });

    function renderRetentionTable() {
      const q = s.search.trim().toLowerCase();
      const rows = store.parcels.filter((p) => {
        if (p.parcelStatus !== 0 || !p.shelvedTime) return false;
        const isRemDue = store.isParcelReminderDue(p);
        const isRemWait = Boolean(p.remindedAt && !store.isParcelExpired(p) && !p.refusalRequestedAt);
        const isOverShelf = store.isParcelExpired(p) && p.isOccupying;
        const isOverPile = store.isParcelExpired(p) && !p.isOccupying;

        if (s.tab === 'ATTENTION' && !(isRemDue || isRemWait || isOverShelf || isOverPile)) return false;
        if (s.tab === 'REMIND_DUE' && !isRemDue) return false;
        if (s.tab === 'REMINDED' && !isRemWait) return false;
        if (s.tab === 'OVERDUE_SHELF' && !isOverShelf) return false;
        if (s.tab === 'OVERDUE_PILE' && !isOverPile) return false;
        if (s.carrier !== 'ALL' && p.carrierName !== s.carrier) return false;
        if (q) {
          const hay = `${p.pickupCode} ${p.waybillNo} ${p.recipientMobile} ${p.carrierName}`.toLowerCase();
          if (!hay.includes(q)) return false;
        }
        return true;
      });

      document.getElementById('retentionCount').textContent = String(rows.length);
      document.getElementById('retentionTableBody').innerHTML = rows.map((p) => {
        const isRemDue = store.isParcelReminderDue(p);
        const isOverShelf = store.isParcelExpired(p) && p.isOccupying;
        const isOverPile = store.isParcelExpired(p) && !p.isOccupying;

        let stageBadge = '<span class="status-badge is-instock">已提醒待取</span>';
        if (isOverShelf) stageBadge = '<span class="status-badge is-hazard">超期占架 · 待移堆</span>';
        else if (isOverPile) stageBadge = '<span class="status-badge is-verify">超期堆在库</span>';
        else if (isRemDue) stageBadge = '<span class="status-badge is-verify">已达提醒时点</span>';

        const actionBtns = [];
        if (isRemDue) actionBtns.push(`<button type="button" class="table-action-btn is-accent-btn" data-raction="remind" data-id="${u.escapeHtml(p.parcelId)}">发短信</button>`);
        if (isOverShelf) actionBtns.push(`<button type="button" class="table-action-btn is-accent-btn" data-raction="move" data-id="${u.escapeHtml(p.parcelId)}">移超期</button>`);
        if (!p.refusalRequestedAt) actionBtns.push(`<button type="button" class="table-action-btn" data-raction="pickup" data-id="${u.escapeHtml(p.parcelId)}">补登</button>`);
        actionBtns.push(`<button type="button" class="table-action-btn" data-raction="detail" data-id="${u.escapeHtml(p.parcelId)}">详情</button>`);

        return `
          <tr>
            <td><button type="button" class="pickup-code-link" data-raction="detail" data-id="${u.escapeHtml(p.parcelId)}">${u.escapeHtml(p.pickupCode)}</button></td>
            <td><div class="cell-stack"><span class="mono">${u.escapeHtml(p.waybillNo)}</span><span class="cell-sub">${u.renderCarrierHtml(p.carrierName)}</span></div></td>
            <td class="mono">${u.escapeHtml(p.recipientMobile)}</td>
            <td>${u.escapeHtml(store.getParcelLocationText(p))}</td>
            <td><div class="cell-stack"><span class="mono">${u.escapeHtml(p.remindTime.slice(5, 16))}</span><span class="cell-sub">${p.remindedAt ? `已发 ${p.remindedAt.slice(5, 16)}` : '未发送'}</span></div></td>
            <td class="mono">${u.escapeHtml(p.expireTime.slice(5, 16))}</td>
            <td>${stageBadge}</td>
            <td class="col-actions"><div class="row-actions">${actionBtns.join('')}</div></td>
          </tr>
        `;
      }).join('');
    }

    document.getElementById('retentionTableBody').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-raction]');
      if (!btn) return;
      const id = btn.dataset.id;
      const act = btn.dataset.raction;
      if (act === 'detail') {
        ui.openParcelDrawer(id);
      } else if (act === 'remind') {
        const res = store.sendRetentionReminder(id);
        ui.showToast(res.ok ? `已向 ${u.maskMobile(res.parcel.recipientMobile)} 发送滞留短信` : res.message, res.ok ? 'success' : 'error');
        renderRetentionView(container);
      } else if (act === 'move') {
        const res = store.moveToOverduePile(id);
        ui.showToast(res.ok ? `包裹 ${res.parcel.pickupCode} 已移入超期堆，原货架计数已扣减` : res.message, res.ok ? 'success' : 'error');
        renderRetentionView(container);
      } else if (act === 'pickup') {
        const res = store.registerSupplementaryPickup(id);
        ui.showToast(res.ok ? `已完成补登出库（${res.parcel.pickupCode}）` : res.message, res.ok ? 'success' : 'error');
        renderRetentionView(container);
      }
    });

    renderRetentionTable();
    ui.probeSlotImages(container);
  }

  // ========================================================================
  // 4. View: #return — 拒收退件
  // ========================================================================

  function renderReturnView(container) {
    const store = HduApp.store;
    const u = HduApp.util;
    const ui = HduApp.ui;
    const s = opsUi.returnView;

    const pendingReturns = store.parcels.filter((p) => p.parcelStatus === 0 && p.refusalRequestedAt);
    const completedReturns = store.parcels.filter((p) => p.parcelStatus === 3);
    const occupyingReturns = pendingReturns.filter((p) => p.isOccupying);
    const eligibleToRequest = store.parcels.filter((p) => p.parcelStatus === 0 && p.shelvedTime && !p.refusalRequestedAt);

    if (!s.selectedParcelId || !pendingReturns.some((p) => p.parcelId === s.selectedParcelId)) {
      s.selectedParcelId = pendingReturns[0]?.parcelId || '';
    }
    const activeReturn = pendingReturns.find((p) => p.parcelId === s.selectedParcelId) || null;

    // Group pending returns by carrier
    const carrierGroupsMap = new Map();
    pendingReturns.forEach((p) => {
      if (!carrierGroupsMap.has(p.carrierName)) carrierGroupsMap.set(p.carrierName, []);
      carrierGroupsMap.get(p.carrierName).push(p);
    });
    const carrierGroups = Array.from(carrierGroupsMap.entries());

    ui.setBanner('拒收退件', [
      { label: '待退件', value: pendingReturns.length, unit: '件' },
      { label: '已退回', value: completedReturns.length, unit: '件' }
    ]);

    container.innerHTML = `
      <section class="workbench-grid" aria-label="拒收退件交接与快递分拣">
        <article class="sheet" data-reveal style="--reveal-index: 0">
          <div class="sheet-header">
            <h2>退件交接台</h2>
          </div>

          <div class="field-group" style="margin-bottom: 12px;">
            <label class="field-label" for="pendingReturnSelect">选择待交接退件</label>
            <select id="pendingReturnSelect" class="input-ctrl mono">
              ${pendingReturns.length ? pendingReturns.map((p) => `
                <option value="${u.escapeHtml(p.parcelId)}" ${p.parcelId === s.selectedParcelId ? 'selected' : ''}>
                  ${u.escapeHtml(p.pickupCode)} · ${u.escapeHtml(p.carrierName)} · ${p.isOccupying ? '占架中' : '超期堆'}
                </option>
              `).join('') : '<option value="">当前无待交接拒收件</option>'}
            </select>
          </div>

          ${activeReturn ? `
            <div class="info-card-panel">
              <div class="info-card-top">
                <span class="drawer-code-big mono">${u.escapeHtml(activeReturn.pickupCode)}</span>
                <span class="status-badge is-verify">拒收原因：收件人拒收</span>
              </div>
              <dl class="spec-grid compact-spec">
                <div class="spec-item"><dt>快递单号</dt><dd class="mono">${u.escapeHtml(activeReturn.waybillNo)}</dd></div>
                <div class="spec-item"><dt>快递公司</dt><dd>${u.renderCarrierHtml(activeReturn.carrierName)}</dd></div>
                <div class="spec-item"><dt>拒收申请时间</dt><dd class="mono">${u.escapeHtml(activeReturn.refusalRequestedAt)}</dd></div>
                <div class="spec-item"><dt>当前存放位置</dt><dd>${u.escapeHtml(store.getParcelLocationText(activeReturn))}</dd></div>
              </dl>
              <div class="form-actions" style="margin-top: 12px;">
                <button id="completeReturnBtn" class="btn btn-primary btn-block" type="button" data-magnetic>确认线下交接 · 登记已退回</button>
                <button id="printHandoverBtn" class="btn btn-outline btn-block" type="button" data-magnetic>预览退件交接单</button>
              </div>
            </div>
          ` : '<p class="empty-desc">所有拒收退件已交接完毕。</p>'}

          <div class="assist-refusal-box">
            <div class="field-label" style="margin-bottom: 6px;">协助登记收件人拒收申请</div>
            <div class="assist-row">
              <select id="assistRefusalSelect" class="input-ctrl mono">
                ${eligibleToRequest.map((p) => `<option value="${u.escapeHtml(p.parcelId)}">${u.escapeHtml(p.pickupCode)} · ${u.escapeHtml(p.carrierName)}</option>`).join('')}
              </select>
              <button id="assistRefusalBtn" class="btn btn-outline btn-sm" type="button" ${eligibleToRequest.length === 0 ? 'disabled' : ''}>列入待退</button>
            </div>
          </div>
        </article>

        <article class="matrix-tray" data-reveal style="--reveal-index: 1" aria-label="按快递公司待退看板">
          <div class="matrix-core" data-spotlight-core>
            <img class="matrix-bg-img" data-slot="assets/images/bg-drafting-texture.png" alt="" hidden />
            <span class="reg-mark reg-tl" aria-hidden="true">+</span>
            <span class="reg-mark reg-tr" aria-hidden="true">+</span>
            <span class="reg-mark reg-bl" aria-hidden="true">+</span>
            <span class="reg-mark reg-br" aria-hidden="true">+</span>

            <div class="matrix-header">
              <h2>按快递公司待退件看板</h2>
            </div>

            <div class="carrier-batch-grid spotlight-grid">
              ${carrierGroups.length ? carrierGroups.map(([carrierName, items]) => `
                <div class="carrier-batch-card">
                  <div class="carrier-batch-head">
                    ${u.renderCarrierHtml(carrierName)}
                    <span class="ledger-count-pill tabular-nums">${items.length} 件待退</span>
                  </div>
                  <div class="batch-tag-list">
                    ${items.map((item) => `<span class="telemetry-badge mono">${u.escapeHtml(item.pickupCode)}</span>`).join('')}
                  </div>
                  <button type="button" class="btn btn-outline btn-sm btn-block batch-return-carrier-btn" data-carrier="${u.escapeHtml(carrierName)}" data-magnetic>
                    确认整批交接给 ${u.escapeHtml(carrierName)}
                  </button>
                </div>
              `).join('') : '<div class="empty-state" style="grid-column:1/-1;"><p class="empty-title">暂无待交接退件</p></div>'}
            </div>

            <div class="bay-telemetry-bar">
              <div class="bay-telemetry-left">
                <span class="telemetry-badge mono">退件交接</span>
                <span class="bay-telemetry-text">按快递公司汇集拒收退件，支持单件核对与整批交接</span>
              </div>
            </div>
          </div>
        </article>
      </section>

      <section class="sheet panel-ledger" data-reveal style="--reveal-index: 0" aria-label="退件记录台账">
        <div class="ledger-head">
          <div class="ledger-title-group">
            <h2>拒收退件台账</h2>
            <span class="ledger-count-pill tabular-nums">共 <strong id="returnCount">0</strong> 条</span>
          </div>
          <div class="status-filter-row" id="returnTabRow">
            <button type="button" class="filter-pill ${s.tab === 'ALL' ? 'is-active' : ''}" data-rttab="ALL">全部 <data>${pendingReturns.length + completedReturns.length}</data></button>
            <button type="button" class="filter-pill ${s.tab === 'PENDING' ? 'is-active' : ''}" data-rttab="PENDING">待交接 <data>${pendingReturns.length}</data></button>
            <button type="button" class="filter-pill ${s.tab === 'RETURNED' ? 'is-active' : ''}" data-rttab="RETURNED">已退回 <data>${completedReturns.length}</data></button>
          </div>
        </div>

        <div class="table-wrap">
          <table class="ledger-table">
            <thead>
              <tr>
                <th>取件码</th>
                <th>快递单号 / 快递公司</th>
                <th>收件人手机号</th>
                <th>拒收申请时间</th>
                <th>退件完成时间</th>
                <th>原货架占用</th>
                <th>状态</th>
                <th class="col-actions">操作</th>
              </tr>
            </thead>
            <tbody id="returnTableBody"></tbody>
          </table>
        </div>
      </section>
    `;

    document.getElementById('pendingReturnSelect').addEventListener('change', (e) => {
      s.selectedParcelId = e.target.value;
      renderReturnView(container);
    });

    const completeBtn = document.getElementById('completeReturnBtn');
    if (completeBtn && activeReturn) {
      completeBtn.addEventListener('click', () => {
        const res = store.completeReturn(activeReturn.parcelId);
        if (!res.ok) {
          ui.showToast(res.message, 'error');
          return;
        }
        ui.showToast(
          `包裹 ${activeReturn.pickupCode} 已完成线下退回交接${res.released ? '，并扣减原货架计数' : ''}`,
          'success'
        );
        renderReturnView(container);
      });
    }

    const printBtn = document.getElementById('printHandoverBtn');
    if (printBtn && activeReturn) {
      printBtn.addEventListener('click', () => ui.openPrintModal('handover', activeReturn));
    }

    document.getElementById('assistRefusalBtn').addEventListener('click', () => {
      const sel = document.getElementById('assistRefusalSelect');
      if (!sel || !sel.value) return;
      const res = store.requestRefusal(sel.value);
      ui.showToast(res.ok ? `已登记 ${res.parcel.pickupCode} 拒收申请，已列入待退清单` : res.message, res.ok ? 'success' : 'error');
      renderReturnView(container);
    });

    container.querySelectorAll('.batch-return-carrier-btn').forEach((btn) => {
      btn.addEventListener('click', () => {
        const cname = btn.dataset.carrier;
        const res = store.batchReturnByCarrier(cname);
        ui.showToast(`已完成 ${cname} ${res.count} 件拒收包裹的批量退件交接`, 'success');
        renderReturnView(container);
      });
    });

    document.getElementById('returnTabRow').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-rttab]');
      if (!btn) return;
      s.tab = btn.dataset.rttab;
      document.querySelectorAll('#returnTabRow [data-rttab]').forEach((b) => b.classList.toggle('is-active', b === btn));
      renderReturnTable();
    });

    function renderReturnTable() {
      const rows = store.parcels.filter((p) => {
        if (!p.refusalRequestedAt && p.parcelStatus !== 3) return false;
        if (s.tab === 'PENDING' && !(p.parcelStatus === 0 && p.refusalRequestedAt)) return false;
        if (s.tab === 'RETURNED' && p.parcelStatus !== 3) return false;
        return true;
      });
      document.getElementById('returnCount').textContent = String(rows.length);

      document.getElementById('returnTableBody').innerHTML = rows.map((p) => {
        const isDone = p.parcelStatus === 3;
        return `
          <tr>
            <td><button type="button" class="pickup-code-link" data-rtact="detail" data-id="${u.escapeHtml(p.parcelId)}">${u.escapeHtml(p.pickupCode)}</button></td>
            <td><div class="cell-stack"><span class="mono">${u.escapeHtml(p.waybillNo)}</span><span class="cell-sub">${u.renderCarrierHtml(p.carrierName)}</span></div></td>
            <td class="mono">${u.escapeHtml(p.recipientMobile)}</td>
            <td class="mono">${u.escapeHtml((p.refusalRequestedAt || '-').slice(5, 16))}</td>
            <td class="mono">${u.escapeHtml(p.returnTime ? p.returnTime.slice(5, 16) : '待交接')}</td>
            <td>${p.isOccupying ? '<span class="status-badge is-instock">占据</span>' : '<span class="status-badge is-intact">未占据</span>'}</td>
            <td>${isDone ? '<span class="status-badge is-returned">已退回</span>' : '<span class="status-badge is-verify">待交接</span>'}</td>
            <td class="col-actions">
              <div class="row-actions">
                ${!isDone ? `<button type="button" class="table-action-btn is-accent-btn" data-rtact="complete" data-id="${u.escapeHtml(p.parcelId)}">确认退回</button>` : ''}
                <button type="button" class="table-action-btn" data-rtact="handover" data-id="${u.escapeHtml(p.parcelId)}">交接单</button>
                <button type="button" class="table-action-btn" data-rtact="detail" data-id="${u.escapeHtml(p.parcelId)}">详情</button>
              </div>
            </td>
          </tr>
        `;
      }).join('');
    }

    document.getElementById('returnTableBody').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-rtact]');
      if (!btn) return;
      const id = btn.dataset.id;
      const act = btn.dataset.rtact;
      if (act === 'detail') ui.openParcelDrawer(id);
      else if (act === 'handover') {
        const p = store.parcels.find((x) => x.parcelId === id);
        if (p) ui.openPrintModal('handover', p);
      } else if (act === 'complete') {
        const res = store.completeReturn(id);
        ui.showToast(res.ok ? `包裹 ${res.parcel.pickupCode} 已退回完成` : res.message, res.ok ? 'success' : 'error');
        renderReturnView(container);
      }
    });

    renderReturnTable();
    ui.probeSlotImages(container);
  }

  HduApp.viewsOps = {
    inbound: renderInboundView,
    outbound: renderOutboundView,
    retention: renderRetentionView,
    return: renderReturnView
  };
})();
