/* ==========================================================================
   杭电云驿 · 多视图应用调度控制器、全局弹窗/抽屉与精密动效系统
   ========================================================================== */

(() => {
  'use strict';

  const HduApp = (window.HduApp = window.HduApp || {});
  const store = HduApp.store;
  const u = HduApp.util;

  const els = {
    sidebarToggle: document.getElementById('sidebarToggle'),
    sidebarNav: document.getElementById('sidebarNav'),
    sidebarMask: document.getElementById('sidebarMask'),
    quickSearchBtn: document.getElementById('quickSearchBtn'),
    deviceStatusBtn: document.getElementById('deviceStatusBtn'),
    deviceStatusMenu: document.getElementById('deviceStatusMenu'),
    operatorChipBtn: document.getElementById('operatorChipBtn'),
    operatorAvatar: document.getElementById('operatorAvatar'),
    operatorName: document.getElementById('operatorName'),
    operatorRole: document.getElementById('operatorRole'),
    liveClock: document.getElementById('liveClock'),
    exportCsvBtn: document.getElementById('exportCsvBtn'),
    exportCsvLabel: document.getElementById('exportCsvLabel'),

    bannerTiltCard: document.getElementById('bannerTiltCard'),
    bannerBgImg: document.getElementById('bannerBgImg'),
    heroTitle: document.getElementById('heroTitle'),
    heroTelemetry: document.getElementById('heroTelemetry'),
    viewContainer: document.getElementById('viewContainer'),

    navBadgeRetention: document.getElementById('navBadgeRetention'),
    navBadgeSend: document.getElementById('navBadgeSend'),
    navBadgeException: document.getElementById('navBadgeException'),
    navBadgeReturn: document.getElementById('navBadgeReturn'),

    drawerBackdrop: document.getElementById('drawerBackdrop'),
    detailDrawer: document.getElementById('detailDrawer'),
    closeDrawerBtn: document.getElementById('closeDrawerBtn'),
    drawerTitle: document.getElementById('drawerTitle'),
    drawerSubId: document.getElementById('drawerSubId'),
    drawerBody: document.getElementById('drawerBody'),
    drawerFooter: document.getElementById('drawerFooter'),

    modalBackdrop: document.getElementById('modalBackdrop'),
    printModal: document.getElementById('printModal'),
    printModalTitle: document.getElementById('printModalTitle'),
    closeModalBtn: document.getElementById('closeModalBtn'),
    cancelPrintBtn: document.getElementById('cancelPrintBtn'),
    confirmPrintBtn: document.getElementById('confirmPrintBtn'),
    printModalBody: document.getElementById('printModalBody'),

    searchModal: document.getElementById('searchModal'),
    closeSearchModalBtn: document.getElementById('closeSearchModalBtn'),
    globalSearchInput: document.getElementById('globalSearchInput'),
    globalSearchResults: document.getElementById('globalSearchResults'),

    operatorModal: document.getElementById('operatorModal'),
    closeOperatorModalBtn: document.getElementById('closeOperatorModalBtn'),
    operatorModalBody: document.getElementById('operatorModalBody'),

    toastRegion: document.getElementById('toastRegion'),
    customCursor: document.getElementById('customCursor')
  };

  // ------------------------------------------------------------------------
  // 1. Toast & Dropdown Shared Component
  // ------------------------------------------------------------------------

  function showToast(message, type = 'info') {
    const item = document.createElement('div');
    item.className = `toast-item is-${type}`;
    item.innerHTML = `<span class="toast-dot" aria-hidden="true"></span><span>${u.escapeHtml(message)}</span>`;
    els.toastRegion.appendChild(item);

    setTimeout(() => {
      item.style.opacity = '0';
      item.style.transform = 'translateY(6px)';
      item.style.transition = 'opacity 180ms ease-out, transform 180ms ease-out';
      setTimeout(() => item.remove(), 200);
    }, 3400);
  }

  const openDropdowns = new Set();

  function createCarrierDropdown({ triggerEl, listboxEl, options, initialValue, placeholder, onSelect }) {
    if (!triggerEl || !listboxEl) return { setValue() {}, close() {} };
    let currentValue = initialValue;
    let highlightedIndex = -1;

    function renderOptions() {
      listboxEl.innerHTML = options.map((opt, idx) => {
        const selected = opt.value === currentValue;
        const iconHtml = opt.icon
          ? `<img class="carrier-icon" src="${u.escapeHtml(opt.icon)}" alt="" width="18" height="18" />`
          : '';
        return `
          <li role="presentation">
            <button type="button" class="carrier-option ${idx === highlightedIndex ? 'is-highlighted' : ''}" role="option" data-value="${u.escapeHtml(opt.value)}" aria-selected="${selected ? 'true' : 'false'}">
              ${iconHtml}
              <span>${u.escapeHtml(opt.label)}</span>
            </button>
          </li>
        `;
      }).join('');
    }

    function updateTrigger() {
      const contentEl = triggerEl.querySelector('.carrier-trigger-content');
      const matched = options.find((o) => o.value === currentValue);
      if (!matched || !matched.value || matched.value === 'ALL') {
        contentEl.innerHTML = matched && matched.value === 'ALL'
          ? u.escapeHtml(matched.label)
          : `<span class="carrier-placeholder">${u.escapeHtml(placeholder || '请选择')}</span>`;
      } else {
        contentEl.innerHTML = u.renderCarrierHtml(matched.label);
      }
    }

    function open() {
      openDropdowns.forEach((fn) => fn());
      highlightedIndex = Math.max(0, options.findIndex((o) => o.value === currentValue));
      renderOptions();
      listboxEl.hidden = false;
      triggerEl.setAttribute('aria-expanded', 'true');
      openDropdowns.add(close);
    }

    function close() {
      listboxEl.hidden = true;
      triggerEl.setAttribute('aria-expanded', 'false');
      highlightedIndex = -1;
      openDropdowns.delete(close);
    }

    function setValue(val, emit = false) {
      currentValue = val;
      updateTrigger();
      if (!listboxEl.hidden) renderOptions();
      if (emit && onSelect) onSelect(val);
    }

    triggerEl.addEventListener('click', (e) => {
      e.stopPropagation();
      if (listboxEl.hidden) open();
      else close();
    });

    triggerEl.addEventListener('keydown', (e) => {
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault();
        if (listboxEl.hidden) {
          open();
          return;
        }
        const dir = e.key === 'ArrowDown' ? 1 : -1;
        highlightedIndex = (highlightedIndex + dir + options.length) % options.length;
        renderOptions();
      } else if (e.key === 'Enter' || e.key === ' ') {
        if (!listboxEl.hidden && highlightedIndex >= 0) {
          e.preventDefault();
          const chosen = options[highlightedIndex];
          setValue(chosen.value, true);
          close();
        }
      } else if (e.key === 'Escape' && !listboxEl.hidden) {
        e.preventDefault();
        close();
      }
    });

    listboxEl.addEventListener('click', (e) => {
      const optBtn = e.target.closest('.carrier-option');
      if (!optBtn) return;
      setValue(optBtn.dataset.value, true);
      close();
      triggerEl.focus();
    });

    renderOptions();
    updateTrigger();

    return { setValue, close };
  }

  document.addEventListener('click', (e) => {
    if (!e.target.closest('.carrier-select')) {
      openDropdowns.forEach((fn) => fn());
    }
  });

  // ------------------------------------------------------------------------
  // 2. Progressive nanobanana Asset Loader & Dynamic Banner Controller
  // ------------------------------------------------------------------------

  function probeSlotImages(rootEl = document) {
    const imgs = rootEl.querySelectorAll('img[data-slot]');
    imgs.forEach((img) => {
      const path = img.getAttribute('data-slot');
      if (!path) return;
      const tester = new Image();
      tester.onload = () => {
        img.src = path;
        img.hidden = false;
        if (path.includes('banner-station-engineering')) {
          const schematic = document.querySelector('.banner-schematic');
          if (schematic) {
            schematic.hidden = true;
            schematic.style.display = 'none';
          }
        }
      };
      tester.src = path;
    });

    if (!store.state.sampleImageAvailable) {
      const sampleTester = new Image();
      sampleTester.onload = () => {
        store.state.sampleImageAvailable = true;
      };
      sampleTester.src = 'assets/images/sample-parcel-inspection.png';
    }
  }

  function setBanner(titleText, metrics) {
    els.heroTitle.textContent = titleText;
    els.heroTelemetry.innerHTML = metrics.map((m) => `
      <div class="telemetry-cell">
        <dt>${u.escapeHtml(m.label)}</dt>
        <dd><output class="tabular-nums">${u.escapeHtml(m.value)}</output>${m.unit ? ` <span class="telemetry-unit">${u.escapeHtml(m.unit)}</span>` : ''}</dd>
      </div>
    `).join('');
  }

  function refreshSidebarBadges() {
    const retentionCnt = store.parcels.filter((p) => store.isParcelReminderDue(p) || (store.isParcelExpired(p) && p.isOccupying)).length;
    const sendCnt = store.sendOrders.filter((o) => o.orderStatus === 0 || o.orderStatus === 1).length;
    const excCnt = store.parcels.filter((p) => p.exceptionType !== null && (p.exceptionStatus === 0 || p.exceptionStatus === 1)).length;
    const returnCnt = store.parcels.filter((p) => p.parcelStatus === 0 && p.refusalRequestedAt).length;

    els.navBadgeRetention.textContent = String(retentionCnt);
    els.navBadgeSend.textContent = String(sendCnt);
    els.navBadgeException.textContent = String(excCnt);
    els.navBadgeReturn.textContent = String(returnCnt);
  }

  function refreshTopbarOperator() {
    const op = store.getCurrentOperator();
    els.operatorAvatar.textContent = op.operName.slice(0, 1);
    els.operatorName.textContent = op.operName;
    els.operatorRole.textContent = `${op.operId} · ${op.role}`;
  }

  // ------------------------------------------------------------------------
  // 3. Drawers & Print Preview Modals (Pickup Tag / Waybill / Handover)
  // ------------------------------------------------------------------------

  function closeAllModalsAndDrawers() {
    els.detailDrawer.hidden = true;
    els.drawerBackdrop.hidden = true;
    els.printModal.hidden = true;
    els.searchModal.hidden = true;
    els.operatorModal.hidden = true;
    els.modalBackdrop.hidden = true;
  }

  function openParcelDrawer(parcelId) {
    const p = store.parcels.find((item) => item.parcelId === parcelId);
    if (!p) return;

    const photos = store.getParcelPhotos(p.parcelId);
    const pickupRec = store.getPickupRecord(p.parcelId);

    els.drawerTitle.textContent = '包裹详情';
    els.drawerSubId.textContent = p.parcelId;

    let evidenceHtml = '';
    if (p.packagingStatus === 1 || photos.length > 0) {
      const media = store.state.sampleImageAvailable
        ? '<img class="photo-frame" src="assets/images/sample-parcel-inspection.png" alt="入库照片存证" />'
        : `<svg viewBox="0 0 400 220" fill="none"><rect width="400" height="220" fill="#232A31"/><rect x="85" y="34" width="230" height="152" rx="4" fill="#C4A076" stroke="#181C20"/><path d="M85 88L148 118L116 172" fill="#8C4830" stroke="#B42318" stroke-width="2"/><text x="16" y="204" fill="#B8C2CC" font-family="IBM Plex Mono, monospace" font-size="11">BENCH-CAM 01 · ARCHIVE</text></svg>`;
      evidenceHtml = `
        <div class="evidence-card">
          <div class="evidence-card-head">
            <span>入库照片存证</span>
            <span class="mono">${u.escapeHtml(photos[0]?.photoTime || p.inboundTime)}</span>
          </div>
          <div class="evidence-media">${media}</div>
        </div>
      `;
    }

    const stCls = p.parcelStatus === 2 ? 'is-dispatched' : (p.parcelStatus === 3 ? 'is-returned' : (p.isOccupying ? 'is-instock' : 'is-verify'));

    els.drawerBody.innerHTML = `
      <div class="drawer-code-banner">
        <div>
          <div class="cell-sub">取件码（货架-层号-序号）</div>
          <div class="drawer-code-big mono">${u.escapeHtml(p.pickupCode)}</div>
        </div>
        <span class="status-badge ${stCls}">${u.escapeHtml(store.PARCEL_STATUS_LABEL[p.parcelStatus])}</span>
      </div>

      <dl class="spec-grid">
        <div class="spec-item"><dt>快递单号</dt><dd class="mono">${u.escapeHtml(p.waybillNo)}</dd></div>
        <div class="spec-item"><dt>快递公司</dt><dd>${u.renderCarrierHtml(p.carrierName)}</dd></div>
        <div class="spec-item"><dt>收件人手机号</dt><dd class="mono">${u.escapeHtml(p.recipientMobile)}</dd></div>
        <div class="spec-item"><dt>当前物理位置</dt><dd>${u.escapeHtml(store.getParcelLocationText(p))}</dd></div>
        <div class="spec-item"><dt>外包装状况</dt><dd>${u.escapeHtml(store.PACKAGING_STATUS_LABEL[p.packagingStatus])}</dd></div>
        <div class="spec-item"><dt>入库操作员</dt><dd>${u.escapeHtml(p.operatorName)}</dd></div>
        <div class="spec-item"><dt>入库时间</dt><dd class="mono">${u.escapeHtml(p.inboundTime)}</dd></div>
        <div class="spec-item"><dt>保管截止时间</dt><dd class="mono">${u.escapeHtml(p.expireTime)}</dd></div>
      </dl>

      ${evidenceHtml}

      <div>
        <h3 style="font-size:14.5px; margin-bottom:10px;">包裹状态追踪</h3>
        <ol class="timeline-list">
          <li class="timeline-item">
            <div class="timeline-title">运单入库登记</div>
            <div class="timeline-meta mono">${u.escapeHtml(p.inboundTime)} · ${u.escapeHtml(p.operatorName)}</div>
          </li>
          ${p.shelvedTime ? `
            <li class="timeline-item">
              <div class="timeline-title">确认上架 · 分配货架库位</div>
              <div class="timeline-meta mono">${u.escapeHtml(p.shelvedTime)} · ${u.escapeHtml(p.shelfNo)} 第 ${p.layerNo} 层</div>
            </li>
          ` : ''}
          ${p.remindedAt ? `
            <li class="timeline-item">
              <div class="timeline-title">发送滞留提醒短信</div>
              <div class="timeline-meta mono">${u.escapeHtml(p.remindedAt)}</div>
            </li>
          ` : ''}
          ${pickupRec ? `
            <li class="timeline-item">
              <div class="timeline-title">包裹出库（${u.escapeHtml(store.PICKUP_METHOD_LABEL[pickupRec.pickupMethod])}）</div>
              <div class="timeline-meta mono">${u.escapeHtml(pickupRec.registerTime)}</div>
            </li>
          ` : ''}
          ${p.returnTime ? `
            <li class="timeline-item">
              <div class="timeline-title">拒收退回交接完成</div>
              <div class="timeline-meta mono">${u.escapeHtml(p.returnTime)}</div>
            </li>
          ` : ''}
        </ol>
      </div>
    `;

    els.drawerFooter.innerHTML = `
      <button id="drawerPrintTagBtn" class="btn btn-primary" type="button" data-magnetic>打印标签</button>
      <button id="drawerNoticeBtn" class="btn btn-outline" type="button" data-magnetic>重发通知</button>
    `;

    document.getElementById('drawerPrintTagBtn').addEventListener('click', () => openPrintModal('pickupTag', p));
    document.getElementById('drawerNoticeBtn').addEventListener('click', () => {
      showToast(`已向收件人 ${u.maskMobile(p.recipientMobile)} 重新推送取件通知（${p.pickupCode}）`, 'success');
    });

    els.drawerBackdrop.hidden = false;
    els.detailDrawer.hidden = false;
    els.closeDrawerBtn.focus();
  }

  function openSendOrderDrawer(orderId) {
    const o = store.sendOrders.find((item) => item.orderId === orderId);
    if (!o) return;
    els.drawerTitle.textContent = '寄件订单档案';
    els.drawerSubId.textContent = o.orderId;

    els.drawerBody.innerHTML = `
      <div class="drawer-code-banner">
        <div>
          <div class="cell-sub">寄件码</div>
          <div class="drawer-code-big mono">${u.escapeHtml(o.sendCode)}</div>
        </div>
        <span class="status-badge is-instock">${u.escapeHtml(store.ORDER_STATUS_LABEL[o.orderStatus])}</span>
      </div>

      <dl class="spec-grid">
        <div class="spec-item"><dt>快递公司</dt><dd>${u.renderCarrierHtml(o.carrierName)}</dd></div>
        <div class="spec-item"><dt>关联运单号</dt><dd class="mono">${u.escapeHtml(o.waybillNo || '待支付后生成')}</dd></div>
        <div class="spec-item"><dt>寄件人</dt><dd>${u.escapeHtml(o.senderName)} · <span class="mono">${u.escapeHtml(o.senderMobile)}</span></dd></div>
        <div class="spec-item"><dt>物品类型</dt><dd>${u.escapeHtml(o.itemType)}</dd></div>
        <div class="spec-item"><dt>实际重量</dt><dd class="mono">${o.actualWeight !== null ? `${o.actualWeight.toFixed(3)} kg` : '未称重'}</dd></div>
        <div class="spec-item"><dt>实际运费</dt><dd class="mono">${o.actualFee !== null ? `¥${o.actualFee.toFixed(2)}` : '未核算'}</dd></div>
        <div class="spec-item"><dt>下单时间</dt><dd class="mono">${u.escapeHtml(o.orderTime)}</dd></div>
        <div class="spec-item"><dt>到站截止</dt><dd class="mono">${u.escapeHtml(o.arrivalDeadline)}</dd></div>
      </dl>

      <div class="info-card-panel">
        <div class="field-label" style="margin-bottom:4px;">收件地址快照</div>
        <div class="cell-sub">${u.escapeHtml(o.receiverName)}（${u.escapeHtml(o.receiverMobile)}）</div>
        <div style="font-size:13.5px; margin-top:4px;">${u.escapeHtml(o.receiverAddress)}</div>
      </div>
    `;

    els.drawerFooter.innerHTML = o.waybillNo
      ? `<button id="drawerWaybillPrintBtn" class="btn btn-primary" type="button" data-magnetic>打印电子面单</button>`
      : `<button id="drawerCloseOkBtn" class="btn btn-outline" type="button">关闭</button>`;

    document.getElementById('drawerWaybillPrintBtn')?.addEventListener('click', () => openPrintModal('waybill', o));
    document.getElementById('drawerCloseOkBtn')?.addEventListener('click', closeAllModalsAndDrawers);

    els.drawerBackdrop.hidden = false;
    els.detailDrawer.hidden = false;
  }

  function openPrintModal(mode, data) {
    if (mode === 'waybill') {
      els.printModalTitle.textContent = '电子快递面单预览（76 × 130 mm）';
      els.printModalBody.innerHTML = `
        <div class="modal-sticker-sheet waybill-sheet">
          <div class="sticker-head">
            ${u.renderCarrierHtml(data.carrierName)}
            <span class="sticker-zone mono">已支付 · ¥${(data.actualFee ?? 0).toFixed(2)}</span>
          </div>
          <div class="sticker-code-row">
            <span class="sticker-code mono" style="font-size:21px;">${u.escapeHtml(data.waybillNo || data.sendCode)}</span>
            <span class="sticker-zone mono">${data.actualWeight ? `${data.actualWeight.toFixed(2)}kg` : '-'}</span>
          </div>
          <div class="waybill-party-box">
            <div><strong>收：</strong>${u.escapeHtml(data.receiverName)} <span class="mono">${u.escapeHtml(data.receiverMobile)}</span></div>
            <div class="cell-sub">${u.escapeHtml(data.receiverAddress)}</div>
          </div>
          <div class="waybill-party-box">
            <div><strong>寄：</strong>${u.escapeHtml(data.senderName)} <span class="mono">${u.escapeHtml(data.senderMobile)}</span></div>
            <div class="cell-sub">${u.escapeHtml(data.originAddress || '下沙校区站')} · 内件：${u.escapeHtml(data.itemType)}</div>
          </div>
          <svg id="modalBarcodeSvg" class="sticker-barcode" viewBox="0 0 260 28" preserveAspectRatio="none"></svg>
        </div>
      `;
      u.renderBarcodeSvg(document.getElementById('modalBarcodeSvg'), data.waybillNo || data.sendCode);
    } else if (mode === 'handover') {
      els.printModalTitle.textContent = '拒收退件交接单预览';
      els.printModalBody.innerHTML = `
        <div class="modal-sticker-sheet">
          <div class="sticker-head">
            <span class="sticker-station">杭电云驿 · 拒收退件交接凭证</span>
            <span class="sticker-damage-tag">收件人拒收</span>
          </div>
          <div class="sticker-code-row">
            <span class="sticker-code mono">${u.escapeHtml(data.pickupCode)}</span>
          </div>
          <div class="sticker-meta mono">
            ${u.renderCarrierHtml(data.carrierName)}
            <span>运单 ${u.escapeHtml(data.waybillNo)}</span>
          </div>
          <div class="sticker-meta mono">
            <span>申请 ${u.escapeHtml(data.refusalRequestedAt || '-')}</span>
            <span>经办 ${u.escapeHtml(store.getCurrentOperator().operName)}</span>
          </div>
          <svg id="modalBarcodeSvg" class="sticker-barcode" viewBox="0 0 260 28" preserveAspectRatio="none"></svg>
        </div>
      `;
      u.renderBarcodeSvg(document.getElementById('modalBarcodeSvg'), data.waybillNo || data.pickupCode);
    } else {
      els.printModalTitle.textContent = '热敏标签预览（70 × 50 mm）';
      const zone = store.SIZE_TO_ZONE[data.sizeCategory] || 'S';
      els.printModalBody.innerHTML = `
        <div class="modal-sticker-sheet">
          <div class="sticker-head">
            <span class="sticker-station">杭电云驿 · 下沙校区站</span>
            <span class="sticker-zone">${u.escapeHtml(data.sizeCategory)} · ${zone}区</span>
          </div>
          <div class="sticker-code-row">
            <span class="sticker-code mono">${u.escapeHtml(data.pickupCode)}</span>
            ${Number(data.packagingStatus) === 1 ? '<span class="sticker-damage-tag">外包装破损</span>' : ''}
          </div>
          <div class="sticker-meta mono">
            ${u.renderCarrierHtml(data.carrierName || '顺丰速运')}
            <span>运单 ${u.escapeHtml(data.waybillNo || '-')}</span>
          </div>
          <div class="sticker-meta mono">
            <span>收件人 ${u.escapeHtml(u.maskMobile(data.recipientMobile))}</span>
            <span>${u.escapeHtml((data.inboundTime || '').slice(0, 16))}</span>
          </div>
          <svg id="modalBarcodeSvg" class="sticker-barcode" viewBox="0 0 260 28" preserveAspectRatio="none"></svg>
        </div>
      `;
      u.renderBarcodeSvg(document.getElementById('modalBarcodeSvg'), data.pickupCode);
    }

    els.modalBackdrop.hidden = false;
    els.printModal.hidden = false;
    els.confirmPrintBtn.focus();
  }

  function openQuickSearchModal() {
    els.modalBackdrop.hidden = false;
    els.searchModal.hidden = false;
    els.globalSearchInput.value = '';
    renderQuickSearchResults('');
    setTimeout(() => els.globalSearchInput.focus(), 40);
  }

  function renderQuickSearchResults(query) {
    const q = query.trim().toLowerCase();
    const parcelHits = store.parcels
      .filter((p) => !q || `${p.pickupCode} ${p.waybillNo} ${p.recipientMobile} ${p.carrierName}`.toLowerCase().includes(q))
      .slice(0, 5);
    const orderHits = store.sendOrders
      .filter((o) => !q || `${o.sendCode} ${o.waybillNo || ''} ${o.senderMobile} ${o.senderName} ${o.carrierName}`.toLowerCase().includes(q))
      .slice(0, 4);

    if (!parcelHits.length && !orderHits.length) {
      els.globalSearchResults.innerHTML = '<div class="empty-desc" style="padding: 16px; text-align:center;">未找到匹配的包裹或寄件订单</div>';
      return;
    }

    els.globalSearchResults.innerHTML = [
      ...parcelHits.map((p) => `
        <button type="button" class="search-hit-row" data-hit-type="parcel" data-id="${u.escapeHtml(p.parcelId)}">
          <div class="hit-left">
            <strong class="mono">${u.escapeHtml(p.pickupCode)}</strong>
            ${u.renderCarrierHtml(p.carrierName)}
            <span class="mono cell-sub">${u.escapeHtml(p.waybillNo)}</span>
          </div>
          <span class="status-badge is-instock">${u.escapeHtml(store.PARCEL_STATUS_LABEL[p.parcelStatus])}</span>
        </button>
      `),
      ...orderHits.map((o) => `
        <button type="button" class="search-hit-row" data-hit-type="order" data-id="${u.escapeHtml(o.orderId)}">
          <div class="hit-left">
            <strong class="mono">${u.escapeHtml(o.sendCode)}</strong>
            ${u.renderCarrierHtml(o.carrierName)}
            <span class="cell-sub">${u.escapeHtml(o.senderName)} · 寄件订单</span>
          </div>
          <span class="status-badge is-verify">${u.escapeHtml(store.ORDER_STATUS_LABEL[o.orderStatus])}</span>
        </button>
      `)
    ].join('');
  }

  function openOperatorSwitchModal() {
    const cur = store.getCurrentOperator();
    els.operatorModalBody.innerHTML = store.operators.map((op) => `
      <button type="button" class="operator-row-card operator-modal-pick ${op.operId === cur.operId ? 'is-current-op' : ''}" data-opid="${u.escapeHtml(op.operId)}">
        <div class="operator-row-left">
          <span class="operator-avatar">${u.escapeHtml(op.operName.slice(0, 1))}</span>
          <div>
            <div><strong>${u.escapeHtml(op.operName)}</strong> <span class="mono cell-sub">${u.escapeHtml(op.operId)}</span></div>
            <div class="cell-sub">${u.escapeHtml(op.role)}</div>
          </div>
        </div>
        <span class="status-badge ${op.operId === cur.operId ? 'is-dispatched' : 'is-intact'}">${op.operId === cur.operId ? '当前执勤' : '切换'}</span>
      </button>
    `).join('');
    els.modalBackdrop.hidden = false;
    els.operatorModal.hidden = false;
  }

  // ------------------------------------------------------------------------
  // 4. Precision Motion Controllers (Works Across All Dynamic Views)
  // ------------------------------------------------------------------------

  const prefersReducedMotion = () => window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  const isFinePointerDevice = () => window.matchMedia('(hover: hover) and (pointer: fine)').matches;

  // 4a. Top Banner Parallax + 3D Tilt + Glare
  function initBannerParallaxAndTilt() {
    if (!isFinePointerDevice() || prefersReducedMotion()) return;
    const card = els.bannerTiltCard;
    const img = els.bannerBgImg;
    if (!card) return;

    let targetTiltX = 0, targetTiltY = 0, curTiltX = 0, curTiltY = 0;
    let targetPx = 0, targetPy = 0, curPx = 0, curPy = 0;
    let rafId = null;

    function tick() {
      curTiltX += (targetTiltX - curTiltX) * 0.14;
      curTiltY += (targetTiltY - curTiltY) * 0.14;
      curPx += (targetPx - curPx) * 0.12;
      curPy += (targetPy - curPy) * 0.12;

      card.style.setProperty('--tilt-x', `${curTiltX.toFixed(3)}deg`);
      card.style.setProperty('--tilt-y', `${curTiltY.toFixed(3)}deg`);
      if (img) {
        img.style.setProperty('--px', `${curPx.toFixed(2)}px`);
        img.style.setProperty('--py', `${curPy.toFixed(2)}px`);
      }

      if (
        Math.abs(targetTiltX - curTiltX) > 0.01 ||
        Math.abs(targetTiltY - curTiltY) > 0.01 ||
        Math.abs(targetPx - curPx) > 0.05 ||
        Math.abs(targetPy - curPy) > 0.05
      ) {
        rafId = requestAnimationFrame(tick);
      } else {
        rafId = null;
      }
    }

    card.addEventListener('pointermove', (e) => {
      if (e.pointerType !== 'mouse') return;
      const rect = card.getBoundingClientRect();
      if (!rect.width || !rect.height) return;
      const nx = (e.clientX - rect.left) / rect.width - 0.5;
      const ny = (e.clientY - rect.top) / rect.height - 0.5;

      targetTiltX = -ny * 4.5;
      targetTiltY = nx * 4.5;
      targetPx = -nx * 18;
      targetPy = -ny * 10;

      card.classList.add('is-tilting');
      card.style.setProperty('--glare-x', `${((nx + 0.5) * 100).toFixed(1)}%`);
      card.style.setProperty('--glare-y', `${((ny + 0.5) * 100).toFixed(1)}%`);
      card.style.setProperty('--glare-opacity', '1');
      if (!rafId) rafId = requestAnimationFrame(tick);
    });

    card.addEventListener('pointerleave', () => {
      targetTiltX = 0; targetTiltY = 0; targetPx = 0; targetPy = 0;
      card.classList.remove('is-tilting');
      card.style.setProperty('--glare-opacity', '0');
      if (!rafId) rafId = requestAnimationFrame(tick);
    });
  }

  // 4b. Dynamic Magnetic Buttons (60px detection radius, max 10px offset)
  function initMagneticButtons() {
    if (!isFinePointerDevice() || prefersReducedMotion()) return;
    const RADIUS = 60;
    const MAX_OFFSET = 10;

    function resetAll() {
      document.querySelectorAll('[data-magnetic]').forEach((btn) => {
        btn.classList.remove('is-magnetized');
        btn.style.setProperty('--mag-x', '0px');
        btn.style.setProperty('--mag-y', '0px');
      });
    }

    document.addEventListener('pointermove', (e) => {
      if (e.pointerType !== 'mouse') return;
      const mx = e.clientX;
      const my = e.clientY;
      document.querySelectorAll('[data-magnetic]').forEach((btn) => {
        if (btn.disabled || btn.offsetParent === null) {
          btn.classList.remove('is-magnetized');
          btn.style.setProperty('--mag-x', '0px');
          btn.style.setProperty('--mag-y', '0px');
          return;
        }
        const rect = btn.getBoundingClientRect();
        const clampedX = Math.max(rect.left, Math.min(mx, rect.right));
        const clampedY = Math.max(rect.top, Math.min(my, rect.bottom));
        const edgeDist = Math.hypot(mx - clampedX, my - clampedY);

        if (edgeDist <= RADIUS) {
          const cx = rect.left + rect.width / 2;
          const cy = rect.top + rect.height / 2;
          const halfDiag = Math.hypot(rect.width / 2, rect.height / 2) + RADIUS;
          const dx = mx - cx;
          const dy = my - cy;
          const dist = Math.hypot(dx, dy);
          let ox = 0;
          let oy = 0;
          if (dist > 0.5) {
            const strength = Math.min(1, dist / Math.max(1, halfDiag * 0.65));
            const mag = strength * MAX_OFFSET;
            ox = (dx / dist) * mag;
            oy = (dy / dist) * mag;
          }
          btn.classList.add('is-magnetized');
          btn.style.setProperty('--mag-x', `${ox.toFixed(2)}px`);
          btn.style.setProperty('--mag-y', `${oy.toFixed(2)}px`);
        } else if (btn.classList.contains('is-magnetized')) {
          btn.classList.remove('is-magnetized');
          btn.style.setProperty('--mag-x', '0px');
          btn.style.setProperty('--mag-y', '0px');
        }
      });
    });

    document.addEventListener('mouseleave', resetAll);
    window.addEventListener('blur', resetAll);
  }

  // 4c. Custom Circular Pointer Cursor (14px -> 40px ring, desktop only)
  function initCustomCursor() {
    const cursor = els.customCursor;
    if (!cursor || !isFinePointerDevice() || prefersReducedMotion()) return;
    document.body.classList.add('has-custom-cursor');

    let curX = -100, curY = -100, targetX = -100, targetY = -100, rafId = null, active = true;
    const HOVER_SEL = 'a, button, input, select, textarea, label[for], [role="button"], [role="option"], [role="radio"], [role="tab"], .bay-layer-btn';

    function tick() {
      if (!active) return;
      curX += (targetX - curX) * 0.24;
      curY += (targetY - curY) * 0.24;
      cursor.style.transform = `translate3d(${curX.toFixed(1)}px, ${curY.toFixed(1)}px, 0)`;
      if (Math.abs(targetX - curX) > 0.2 || Math.abs(targetY - curY) > 0.2) {
        rafId = requestAnimationFrame(tick);
      } else {
        rafId = null;
      }
    }

    function onTouchStart() {
      active = false;
      document.body.classList.remove('has-custom-cursor');
      cursor.classList.remove('is-visible', 'is-hover', 'is-down');
      window.removeEventListener('touchstart', onTouchStart);
    }
    window.addEventListener('touchstart', onTouchStart, { passive: true });

    document.addEventListener('pointermove', (e) => {
      if (!active || e.pointerType !== 'mouse') return;
      targetX = e.clientX;
      targetY = e.clientY;
      if (!cursor.classList.contains('is-visible')) {
        curX = targetX;
        curY = targetY;
        cursor.classList.add('is-visible');
      }
      cursor.classList.toggle('is-hover', Boolean(e.target && e.target.closest(HOVER_SEL)));
      if (!rafId) rafId = requestAnimationFrame(tick);
    });

    document.addEventListener('pointerdown', (e) => {
      if (active && e.pointerType === 'mouse') cursor.classList.add('is-down');
    });
    document.addEventListener('pointerup', () => {
      if (active) cursor.classList.remove('is-down');
    });
    document.addEventListener('mouseleave', () => {
      cursor.classList.remove('is-visible', 'is-hover', 'is-down');
    });
  }

  // 4d. Multi-View 240px Cursor Spotlight (Supports all [data-spotlight-core] panels)
  let lastSpotlightPos = null;

  function applySpotlightToCore(core, clientX, clientY) {
    const coreRect = core.getBoundingClientRect();
    if (
      clientX >= coreRect.left &&
      clientX <= coreRect.right &&
      clientY >= coreRect.top &&
      clientY <= coreRect.bottom
    ) {
      core.style.setProperty('--spot-x', `${(clientX - coreRect.left).toFixed(1)}px`);
      core.style.setProperty('--spot-y', `${(clientY - coreRect.top).toFixed(1)}px`);
      core.style.setProperty('--spot-opacity', '1');
      core.querySelectorAll('.rack-grid, .spotlight-grid').forEach((grid) => {
        const gRect = grid.getBoundingClientRect();
        grid.style.setProperty('--grid-spot-x', `${(clientX - gRect.left).toFixed(1)}px`);
        grid.style.setProperty('--grid-spot-y', `${(clientY - gRect.top).toFixed(1)}px`);
      });
    } else {
      core.style.setProperty('--spot-opacity', '0');
      core.querySelectorAll('.rack-grid, .spotlight-grid').forEach((grid) => {
        grid.style.setProperty('--grid-spot-x', '-400px');
        grid.style.setProperty('--grid-spot-y', '-400px');
      });
    }
  }

  function initGlobalSpotlights() {
    if (!isFinePointerDevice() || prefersReducedMotion()) return;
    document.addEventListener('pointermove', (e) => {
      if (e.pointerType !== 'mouse') return;
      lastSpotlightPos = { x: e.clientX, y: e.clientY };
      document.querySelectorAll('[data-spotlight-core]').forEach((core) => {
        applySpotlightToCore(core, e.clientX, e.clientY);
      });
    });
  }

  function refreshSpotlights() {
    if (!lastSpotlightPos) return;
    document.querySelectorAll('[data-spotlight-core]').forEach((core) => {
      applySpotlightToCore(core, lastSpotlightPos.x, lastSpotlightPos.y);
    });
  }

  // 4e. Scroll Reveal per Route Change
  function runScrollReveal(root = document) {
    const targets = Array.from(root.querySelectorAll('[data-reveal]'));
    if (!targets.length || prefersReducedMotion() || typeof IntersectionObserver === 'undefined') {
      targets.forEach((el) => el.classList.add('is-revealed', 'is-reveal-done'));
      return;
    }

    document.body.classList.add('reveal-ready');
    void document.body.offsetHeight;

    const revealEl = (el) => {
      if (el.classList.contains('is-revealed')) return;
      el.classList.add('is-revealed');
      setTimeout(() => el.classList.add('is-reveal-done'), 560);
    };

    const observer = new IntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (entry.isIntersecting) {
            revealEl(entry.target);
            observer.unobserve(entry.target);
          }
        });
      },
      { threshold: 0.15 }
    );

    targets.forEach((el) => observer.observe(el));

    requestAnimationFrame(() => {
      const vh = window.innerHeight || document.documentElement.clientHeight;
      targets.forEach((el) => {
        const rect = el.getBoundingClientRect();
        if (rect.top < vh * 0.96 && rect.bottom > 0) {
          revealEl(el);
          observer.unobserve(el);
        }
      });
    });
  }

  // ------------------------------------------------------------------------
  // 5. Router & Export
  // ------------------------------------------------------------------------

  const ROUTES = {
    inbound:    (c, p) => HduApp.viewsOps.inbound(c, p),
    outbound:   (c, p) => HduApp.viewsOps.outbound(c, p),
    retention:  (c, p) => HduApp.viewsOps.retention(c, p),
    return:     (c, p) => HduApp.viewsOps.return(c, p),
    send:       (c, p) => HduApp.viewsAdmin.send(c, p),
    exception:  (c, p) => HduApp.viewsAdmin.exception(c, p),
    masterdata: (c, p) => HduApp.viewsAdmin.masterdata(c, p),
    accounts:   (c, p) => HduApp.viewsAdmin.accounts(c, p)
  };

  function setMobileSidebar(open) {
    els.sidebarNav.classList.toggle('is-open', open);
    els.sidebarMask.hidden = !open;
    els.sidebarToggle.setAttribute('aria-expanded', open ? 'true' : 'false');
  }

  function navigate(routeName, params = {}) {
    const route = ROUTES[routeName] ? routeName : 'inbound';
    store.state.currentRoute = route;
    if (window.location.hash !== `#${route}`) {
      history.replaceState(null, '', `#${route}`);
    }

    document.querySelectorAll('.nav-item').forEach((btn) => {
      const active = btn.dataset.nav === route;
      btn.classList.toggle('is-active', active);
      btn.setAttribute('aria-current', active ? 'page' : 'false');
      const dot = btn.querySelector('.nav-active-dot');
      if (dot) dot.hidden = !active;
    });

    els.viewContainer.innerHTML = '';
    ROUTES[route](els.viewContainer, params);
    refreshSidebarBadges();
    runScrollReveal(els.viewContainer);
    setMobileSidebar(false);
  }

  function exportCurrentCsv() {
    const route = store.state.currentRoute;
    let headers = [];
    let rows = [];
    let filename = '杭电云驿_台账.csv';

    if (route === 'send') {
      headers = ['寄件订单号', '寄件码', '快递公司', '运单号', '寄件人', '物品类型', '实际重量(kg)', '实际运费(元)', '状态'];
      rows = store.sendOrders.map((o) => [o.orderId, o.sendCode, o.carrierName, o.waybillNo || '', o.senderName, o.itemType, o.actualWeight ?? '', o.actualFee ?? '', store.ORDER_STATUS_LABEL[o.orderStatus]]);
      filename = '杭电云驿_寄件订单台账.csv';
    } else if (route === 'outbound') {
      headers = ['出库编号', '包裹编号', '取件码', '出库方式', '登记时间', '经办人'];
      rows = store.pickupRecords.map((r) => {
        const p = store.parcels.find((x) => x.parcelId === r.parcelId);
        return [r.pickupId, r.parcelId, p ? p.pickupCode : '', store.PICKUP_METHOD_LABEL[r.pickupMethod], r.registerTime, r.operId || r.kioskCode || ''];
      });
      filename = '杭电云驿_出库记录台账.csv';
    } else {
      headers = ['包裹编号', '取件码', '快递公司', '快递单号', '收件人手机号', '货架号', '层号', '尺寸类别', '外包装', '入库时间', '状态'];
      rows = store.parcels.map((p) => [p.parcelId, p.pickupCode, p.carrierName, p.waybillNo, p.recipientMobile, p.shelfNo, p.layerNo, p.sizeCategory, store.PACKAGING_STATUS_LABEL[p.packagingStatus], p.inboundTime, store.PARCEL_STATUS_LABEL[p.parcelStatus]]);
      filename = '杭电云驿_到件台账.csv';
    }

    const csv = [headers.join(','), ...rows.map((r) => r.map((v) => `"${String(v ?? '').replace(/"/g, '""')}"`).join(','))].join('\r\n');
    const blob = new Blob([`\uFEFF${csv}`], { type: 'text/csv;charset=utf-8;' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    a.remove();
    URL.revokeObjectURL(url);
    showToast(`已导出当前模块台账（${rows.length} 条）`, 'success');
  }

  // Expose public UI APIs before modules execute
  HduApp.ui = {
    showToast,
    createCarrierDropdown,
    probeSlotImages,
    setBanner,
    refreshSidebarBadges,
    refreshTopbarOperator,
    refreshSpotlights,
    openParcelDrawer,
    openSendOrderDrawer,
    openPrintModal
  };
  HduApp.navigate = navigate;

  // ------------------------------------------------------------------------
  // 6. Global Shell Events & Bootstrap
  // ------------------------------------------------------------------------

  function initGlobalEvents() {
    document.querySelectorAll('.nav-item').forEach((btn) => {
      btn.addEventListener('click', () => navigate(btn.dataset.nav));
    });

    els.sidebarToggle.addEventListener('click', () => setMobileSidebar(!els.sidebarNav.classList.contains('is-open')));
    els.sidebarMask.addEventListener('click', () => setMobileSidebar(false));
    els.quickSearchBtn.addEventListener('click', openQuickSearchModal);
    els.operatorChipBtn.addEventListener('click', openOperatorSwitchModal);
    els.exportCsvBtn.addEventListener('click', exportCurrentCsv);

    els.deviceStatusBtn?.addEventListener('click', (e) => {
      e.stopPropagation();
      const willOpen = els.deviceStatusMenu.hidden;
      els.deviceStatusMenu.hidden = !willOpen;
      els.deviceStatusBtn.setAttribute('aria-expanded', willOpen ? 'true' : 'false');
    });

    document.addEventListener('click', (e) => {
      if (els.deviceStatusMenu && !els.deviceStatusMenu.hidden && !e.target.closest('.topbar-device-wrap')) {
      els.deviceStatusMenu.hidden = true;
      els.deviceStatusBtn.setAttribute('aria-expanded', 'false');
    }
    });

    els.closeDrawerBtn.addEventListener('click', closeAllModalsAndDrawers);
    els.drawerBackdrop.addEventListener('click', closeAllModalsAndDrawers);
    els.closeModalBtn.addEventListener('click', closeAllModalsAndDrawers);
    els.cancelPrintBtn.addEventListener('click', closeAllModalsAndDrawers);
    els.closeSearchModalBtn.addEventListener('click', closeAllModalsAndDrawers);
    els.closeOperatorModalBtn.addEventListener('click', closeAllModalsAndDrawers);
    els.modalBackdrop.addEventListener('click', closeAllModalsAndDrawers);

    els.confirmPrintBtn.addEventListener('click', () => {
      closeAllModalsAndDrawers();
      showToast('已发送至站内热敏打印设备', 'success');
    });

    els.globalSearchInput.addEventListener('input', (e) => renderQuickSearchResults(e.target.value));
    els.globalSearchResults.addEventListener('click', (e) => {
      const row = e.target.closest('.search-hit-row');
      if (!row) return;
      closeAllModalsAndDrawers();
      if (row.dataset.hitType === 'parcel') openParcelDrawer(row.dataset.id);
      else openSendOrderDrawer(row.dataset.id);
    });

    els.operatorModalBody.addEventListener('click', (e) => {
      const card = e.target.closest('.operator-modal-pick');
      if (!card) return;
      store.setCurrentOperator(card.dataset.opid);
      refreshTopbarOperator();
      closeAllModalsAndDrawers();
      showToast(`当前执勤操作员已切换为 ${store.getCurrentOperator().operName}`, 'success');
      if (store.state.currentRoute === 'accounts') navigate('accounts');
    });

    window.addEventListener('hashchange', () => {
      const h = window.location.hash.replace('#', '');
      if (ROUTES[h] && h !== store.state.currentRoute) navigate(h);
    });

    document.addEventListener('keydown', (e) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        openQuickSearchModal();
      } else if (e.key === 'Escape') {
        if (els.deviceStatusMenu && !els.deviceStatusMenu.hidden) {
          els.deviceStatusMenu.hidden = true;
          els.deviceStatusBtn.setAttribute('aria-expanded', 'false');
        }
        if (openDropdowns.size > 0) openDropdowns.forEach((fn) => fn());
        else closeAllModalsAndDrawers();
      }
    });
  }

  function updateClock() {
    els.liveClock.textContent = u.formatTimestamp(new Date());
  }

  function bootstrap() {
    updateClock();
    setInterval(updateClock, 1000);
    refreshTopbarOperator();
    probeSlotImages(document);
    initGlobalEvents();
    initBannerParallaxAndTilt();
    initMagneticButtons();
    initCustomCursor();
    initGlobalSpotlights();
    runScrollReveal(document);

    const initialHash = window.location.hash.replace('#', '');
    navigate(ROUTES[initialHash] ? initialHash : 'inbound');
  }

  bootstrap();
})();
