/* ==========================================================================
   杭电云驿 · 寄件、异常与系统维护四模块视图
   5. #send       寄件总览（核验称重计费 + 待揽收/超时取消 + 寄件订单台账）
   6. #exception  异常件处理（调查建档结论 + 出入库影像对比 + 异常台账）
   7. #masterdata 货架库位与资费（shelf_location 盘点维护 + tariff_standard 版本管理）
   8. #accounts   账户与人员权限（operator 执勤权限 + user_account 手机号与包裹关联）
   ========================================================================== */

(() => {
  'use strict';

  const HduApp = (window.HduApp = window.HduApp || {});

  const adminUi = {
    send: {
      selectedOrderId: '',
      statusFilter: 'ALL',
      carrier: 'ALL',
      search: ''
    },
    exception: {
      selectedParcelId: '',
      statusFilter: 'ALL'
    },
    masterdata: {
      selectedZone: 'S',
      editingTariffId: null
    },
    accounts: {
      search: '',
      selectedUserId: ''
    }
  };

  // ========================================================================
  // 5. View: #send — 寄件办理与揽收
  // ========================================================================

  function renderSendView(container, routeParams = {}) {
    const store = HduApp.store;
    const u = HduApp.util;
    const ui = HduApp.ui;
    const s = adminUi.send;

    if (routeParams.presetOrderId) s.selectedOrderId = routeParams.presetOrderId;

    const orders = store.sendOrders;
    const pendingOrders = orders.filter((o) => o.orderStatus === 0);
    const paidWaitCollect = orders.filter((o) => o.orderStatus === 1);
    const collected = orders.filter((o) => o.orderStatus === 2);
    const timedOut = orders.filter((o) => store.isOrderTimedOut(o));

    if (!s.selectedOrderId || !orders.some((o) => o.orderId === s.selectedOrderId)) {
      s.selectedOrderId = pendingOrders[0]?.orderId || paidWaitCollect[0]?.orderId || orders[0]?.orderId || '';
    }
    const activeOrder = orders.find((o) => o.orderId === s.selectedOrderId) || null;
    const matchedTariff = activeOrder
      ? (store.tariffStandards.find((t) => t.tariffId === activeOrder.tariffId) || store.findTariffForCarrier(activeOrder.carrierName))
      : null;

    // Group paid orders by carrier for batch collection
    const collectGroups = new Map();
    paidWaitCollect.forEach((o) => {
      if (!collectGroups.has(o.carrierName)) collectGroups.set(o.carrierName, []);
      collectGroups.get(o.carrierName).push(o);
    });

    ui.setBanner('寄件总览', [
      { label: '待办理', value: pendingOrders.length, unit: '单' },
      { label: '待揽收', value: paidWaitCollect.length, unit: '单' },
      { label: '已揽收', value: collected.length, unit: '单' }
    ]);

    container.innerHTML = `
      <section class="workbench-grid" aria-label="现场寄件办理与揽收批次">
        <!-- Left (5fr): Verification, Weighing & Waybill Desk -->
        <article class="sheet" data-reveal style="--reveal-index: 0">
          <div class="sheet-header">
            <h2>寄件核验与结算</h2>
          </div>

          <div class="field-group" style="margin-bottom: 12px;">
            <label class="field-label" for="sendOrderSelect">选择寄件码订单</label>
            <select id="sendOrderSelect" class="input-ctrl mono">
              ${orders.map((o) => `
                <option value="${u.escapeHtml(o.orderId)}" ${o.orderId === s.selectedOrderId ? 'selected' : ''}>
                  ${u.escapeHtml(o.sendCode)} · ${u.escapeHtml(o.carrierName)} · ${u.escapeHtml(store.ORDER_STATUS_LABEL[o.orderStatus])}
                </option>
              `).join('')}
            </select>
          </div>

          ${activeOrder ? `
            <div class="info-card-panel">
              <div class="info-card-top">
                <span class="drawer-code-big mono">${u.escapeHtml(activeOrder.sendCode)}</span>
                <span class="status-badge ${activeOrder.orderStatus === 2 ? 'is-dispatched' : (activeOrder.orderStatus === 1 ? 'is-instock' : (activeOrder.orderStatus >= 3 ? 'is-hazard' : 'is-verify'))}">
                  ${u.escapeHtml(store.ORDER_STATUS_LABEL[activeOrder.orderStatus])}
                </span>
              </div>
              <dl class="spec-grid compact-spec">
                <div class="spec-item"><dt>快递公司</dt><dd>${u.renderCarrierHtml(activeOrder.carrierName)}</dd></div>
                <div class="spec-item"><dt>物品类型</dt><dd>${u.escapeHtml(activeOrder.itemType)}</dd></div>
                <div class="spec-item"><dt>寄件人快照</dt><dd>${u.escapeHtml(activeOrder.senderName)} · <span class="mono">${u.escapeHtml(activeOrder.senderMobile)}</span></dd></div>
                <div class="spec-item"><dt>适用资费</dt><dd class="mono">${matchedTariff ? `首重 ¥${matchedTariff.baseFee} · 续重 ¥${matchedTariff.stepFee}/kg` : '按实际称重核算'}</dd></div>
                <div class="spec-item"><dt>出发地点</dt><dd>${u.escapeHtml(activeOrder.originAddress || '杭电下沙校区站')}</dd></div>
                <div class="spec-item"><dt>收件人</dt><dd>${u.escapeHtml(activeOrder.receiverName)} · <span class="mono">${u.escapeHtml(activeOrder.receiverMobile)}</span></dd></div>
              </dl>
              <div class="addr-snapshot-line"><strong>目的地：</strong>${u.escapeHtml(activeOrder.receiverAddress)}</div>
            </div>

            ${activeOrder.orderStatus === 0 ? `
              <form id="sendProcessForm" class="inbound-form" style="margin-top: 14px;" novalidate>
                <div class="form-row-2">
                  <div class="field-group">
                    <span class="field-label">实名核验结果</span>
                    <div class="segmented-group is-two-col" id="identityGroup">
                      <button type="button" class="seg-btn ${activeOrder.identityResult !== 0 ? 'is-selected' : ''}" data-idres="1">通过</button>
                      <button type="button" class="seg-btn is-hazard-opt ${activeOrder.identityResult === 0 ? 'is-selected' : ''}" data-idres="0">不通过</button>
                    </div>
                  </div>
                  <div class="field-group">
                    <span class="field-label">开箱验视结果</span>
                    <div class="segmented-group is-two-col" id="inspectionGroup">
                      <button type="button" class="seg-btn ${activeOrder.inspectionResult !== 0 ? 'is-selected' : ''}" data-insres="1">通过</button>
                      <button type="button" class="seg-btn is-hazard-opt ${activeOrder.inspectionResult === 0 ? 'is-selected' : ''}" data-insres="0">不通过 · 拒收</button>
                    </div>
                  </div>
                </div>

                <div class="form-row-2">
                  <div class="field-group">
                    <label class="field-label" for="actualWeightInput">实际重量（kg）</label>
                    <input id="actualWeightInput" class="input-ctrl mono" type="number" step="0.01" min="0.05" placeholder="例如 1.50" value="${activeOrder.actualWeight ?? '1.50'}" />
                  </div>
                  <div class="field-group">
                    <label class="field-label" for="actualFeeInput">实际运费（元）</label>
                    <input id="actualFeeInput" class="input-ctrl mono" type="number" step="0.5" min="0" value="${activeOrder.actualFee ?? (matchedTariff ? store.calculateFeeByTariff(matchedTariff, 1.5) : 12)}" />
                  </div>
                </div>

                <div class="form-actions">
                  <button type="submit" class="btn btn-primary btn-block" data-magnetic>保存核验并推送线上支付</button>
                  <div class="form-secondary-actions">
                    <button id="mockPayReceiptBtn" class="btn btn-outline" type="button" data-magnetic ${activeOrder.actualFee === null ? 'disabled' : ''}>模拟支付回执 · 出单号</button>
                    <button id="cancelSendBtn" class="btn btn-outline btn-danger-ghost" type="button" data-magnetic>取消订单</button>
                  </div>
                </div>
              </form>
            ` : `
              <div class="form-actions" style="margin-top: 14px;">
                ${activeOrder.waybillNo ? `<div class="shelf-binding-bar"><span class="shelf-cap-meta">关联快递单号</span><strong class="mono">${u.escapeHtml(activeOrder.waybillNo)}</strong></div>` : ''}
                ${activeOrder.latePayFlag ? '<div class="late-pay-alert">该已取消订单收到迟到支付回执，保持已取消状态，请转线下人工原路退回费用。</div>' : ''}
                <div class="form-secondary-actions">
                  ${activeOrder.orderStatus === 1 ? `<button id="collectSingleBtn" class="btn btn-primary" type="button" data-magnetic>确认快递员已揽收</button>` : ''}
                  ${activeOrder.waybillNo ? `<button id="printWaybillBtn" class="btn btn-outline" type="button" data-magnetic>打印电子面单</button>` : ''}
                  <button id="openOrderDetailBtn" class="btn btn-outline" type="button" data-magnetic>查看订单详情</button>
                </div>
              </div>
            `}
          ` : ''}
        </article>

        <!-- Right (7fr): Paid Awaiting Collection + Timeout Cleanup Board -->
        <article class="matrix-tray" data-reveal style="--reveal-index: 1" aria-label="待揽收批次与超时取消看板">
          <div class="matrix-core" data-spotlight-core>
            <img class="matrix-bg-img" data-slot="assets/images/bg-drafting-texture.png" alt="" hidden />
            <span class="reg-mark reg-tl" aria-hidden="true">+</span>
            <span class="reg-mark reg-tr" aria-hidden="true">+</span>
            <span class="reg-mark reg-bl" aria-hidden="true">+</span>
            <span class="reg-mark reg-br" aria-hidden="true">+</span>

            <div class="matrix-header">
              <h2>待揽收批次与超时管理</h2>
            </div>

            <div class="carrier-batch-grid spotlight-grid">
              ${collectGroups.size ? Array.from(collectGroups.entries()).map(([cname, list]) => `
                <div class="carrier-batch-card">
                  <div class="carrier-batch-head">
                    ${u.renderCarrierHtml(cname)}
                    <span class="ledger-count-pill tabular-nums">${list.length} 单已付待揽</span>
                  </div>
                  <div class="batch-tag-list">
                    ${list.map((o) => `<span class="telemetry-badge mono">${u.escapeHtml(o.waybillNo || o.sendCode)}</span>`).join('')}
                  </div>
                  <button type="button" class="btn btn-outline btn-sm btn-block batch-collect-btn" data-carrier="${u.escapeHtml(cname)}" data-magnetic>
                    一键揽收登记（${u.escapeHtml(cname)}）
                  </button>
                </div>
              `).join('') : '<div class="carrier-batch-card"><div class="carrier-batch-head"><strong>当前无待揽收面单</strong></div><p class="rule-hint-line">核验称重并支付成功生成单号后将自动汇入此看板。</p></div>'}

              <div class="carrier-batch-card is-timeout-card">
                <div class="carrier-batch-head">
                  <strong>超时未到站订单</strong>
                  <span class="status-badge ${timedOut.length ? 'is-hazard' : 'is-intact'}">${timedOut.length} 单超期</span>
                </div>
                <div class="batch-tag-list">
                  ${timedOut.map((o) => `<span class="telemetry-badge mono">${u.escapeHtml(o.sendCode)}</span>`).join('') || '<span class="cell-sub">暂无超时未到站订单</span>'}
                </div>
                <button id="batchCancelTimeoutBtn" type="button" class="btn btn-outline btn-danger-ghost btn-sm btn-block" data-magnetic ${timedOut.length === 0 ? 'disabled' : ''}>
                  执行超时取消（${timedOut.length} 单）
                </button>
              </div>
            </div>

            <div class="bay-telemetry-bar">
              <div class="bay-telemetry-left">
                <span class="telemetry-badge mono">揽收总控</span>
                <span class="bay-telemetry-text">实名与验视通过后称重计费，支付完成即可打印面单交接</span>
              </div>
            </div>
          </div>
        </article>
      </section>

      <section class="sheet panel-ledger" data-reveal style="--reveal-index: 0" aria-label="寄件订单台账">
        <div class="ledger-head">
          <div class="ledger-title-group">
            <h2>寄件订单台账</h2>
            <span class="ledger-count-pill tabular-nums">共 <strong id="sendTableCount">0</strong> 条</span>
          </div>
          <div class="ledger-controls">
            <div class="search-box">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="11" cy="11" r="8" /><line x1="21" y1="21" x2="16.65" y2="16.65" /></svg>
              <input id="sendSearchInput" class="search-input" type="search" placeholder="寄件码 / 单号 / 寄件人" value="${u.escapeHtml(s.search)}" />
            </div>
            <div class="carrier-select filter-carrier-select">
              <button type="button" id="sendCarrierTrigger" class="carrier-select-trigger input-ctrl filter-select" aria-haspopup="listbox" aria-expanded="false">
                <span class="carrier-trigger-content">全部快递公司</span>
                <svg class="select-chevron" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="6 9 12 15 18 9" /></svg>
              </button>
              <ul id="sendCarrierListbox" class="carrier-dropdown" role="listbox" hidden></ul>
            </div>
          </div>
        </div>

        <div class="status-filter-row" id="sendStatusRow">
          <button type="button" class="filter-pill ${s.statusFilter === 'ALL' ? 'is-active' : ''}" data-sstatus="ALL">全部 <data>${orders.length}</data></button>
          <button type="button" class="filter-pill ${s.statusFilter === '0' ? 'is-active' : ''}" data-sstatus="0">待寄出 <data>${pendingOrders.length}</data></button>
          <button type="button" class="filter-pill ${s.statusFilter === '1' ? 'is-active' : ''}" data-sstatus="1">已支付 <data>${paidWaitCollect.length}</data></button>
          <button type="button" class="filter-pill ${s.statusFilter === '2' ? 'is-active' : ''}" data-sstatus="2">已揽收 <data>${collected.length}</data></button>
          <button type="button" class="filter-pill ${s.statusFilter === '3' ? 'is-active' : ''}" data-sstatus="3">已取消 <data>${orders.filter((o) => o.orderStatus === 3).length}</data></button>
          <button type="button" class="filter-pill ${s.statusFilter === '4' ? 'is-active' : ''}" data-sstatus="4">已拒收 <data>${orders.filter((o) => o.orderStatus === 4).length}</data></button>
        </div>

        <div class="table-wrap">
          <table class="ledger-table">
            <thead>
              <tr>
                <th>寄件码</th>
                <th>快递单号 / 快递公司</th>
                <th>寄件人 / 物品</th>
                <th>出发地 → 目的地</th>
                <th>重量 / 运费</th>
                <th>实名与验视</th>
                <th>订单状态</th>
                <th class="col-actions">操作</th>
              </tr>
            </thead>
            <tbody id="sendTableBody"></tbody>
          </table>
        </div>
      </section>
    `;

    let identityVal = activeOrder && activeOrder.identityResult === 0 ? 0 : 1;
    let inspectionVal = activeOrder && activeOrder.inspectionResult === 0 ? 0 : 1;

    document.getElementById('sendOrderSelect').addEventListener('change', (e) => {
      s.selectedOrderId = e.target.value;
      renderSendView(container);
    });

    const idGroup = document.getElementById('identityGroup');
    if (idGroup) {
      idGroup.addEventListener('click', (e) => {
        const btn = e.target.closest('[data-idres]');
        if (!btn) return;
        identityVal = Number(btn.dataset.idres);
        idGroup.querySelectorAll('[data-idres]').forEach((b) => b.classList.toggle('is-selected', b === btn));
      });
    }

    const insGroup = document.getElementById('inspectionGroup');
    if (insGroup) {
      insGroup.addEventListener('click', (e) => {
        const btn = e.target.closest('[data-insres]');
        if (!btn) return;
        inspectionVal = Number(btn.dataset.insres);
        insGroup.querySelectorAll('[data-insres]').forEach((b) => b.classList.toggle('is-selected', b === btn));
      });
    }

    const wInput = document.getElementById('actualWeightInput');
    const fInput = document.getElementById('actualFeeInput');
    if (wInput && fInput && matchedTariff) {
      wInput.addEventListener('input', () => {
        const est = store.calculateFeeByTariff(matchedTariff, wInput.value);
        if (est !== null) fInput.value = String(est);
      });
    }

    const sendForm = document.getElementById('sendProcessForm');
    if (sendForm && activeOrder) {
      sendForm.addEventListener('submit', (e) => {
        e.preventDefault();
        const res = store.processSendVerification(activeOrder.orderId, {
          identityResult: identityVal,
          inspectionResult: inspectionVal,
          actualWeight: wInput ? wInput.value : 0,
          actualFee: fInput ? fInput.value : 0
        });
        ui.showToast(res.message, res.ok && !res.rejected && !res.identityFailed ? 'success' : 'error');
        renderSendView(container);
      });
    }

    const mockPayBtn = document.getElementById('mockPayReceiptBtn');
    if (mockPayBtn && activeOrder) {
      mockPayBtn.addEventListener('click', () => {
        const res = store.confirmSendPayment(activeOrder.orderId);
        ui.showToast(
          res.ok ? `支付成功，已获取运单号 ${res.order.waybillNo}，请打印电子面单` : res.message,
          res.ok ? 'success' : 'error'
        );
        renderSendView(container);
      });
    }

    const cancelSendBtn = document.getElementById('cancelSendBtn');
    if (cancelSendBtn && activeOrder) {
      cancelSendBtn.addEventListener('click', () => {
        const res = store.cancelSendOrder(activeOrder.orderId, 0);
        ui.showToast(res.ok ? `寄件订单 ${activeOrder.sendCode} 已取消（用户主动取消）` : res.message, res.ok ? 'info' : 'error');
        renderSendView(container);
      });
    }

    const collectSingleBtn = document.getElementById('collectSingleBtn');
    if (collectSingleBtn && activeOrder) {
      collectSingleBtn.addEventListener('click', () => {
        const res = store.confirmSendCollect(activeOrder.orderId);
        ui.showToast(res.ok ? `运单 ${res.order.waybillNo} 已登记快递员揽收` : res.message, res.ok ? 'success' : 'error');
        renderSendView(container);
      });
    }

    const printWaybillBtn = document.getElementById('printWaybillBtn');
    if (printWaybillBtn && activeOrder) {
      printWaybillBtn.addEventListener('click', () => ui.openPrintModal('waybill', activeOrder));
    }

    const openDetailBtn = document.getElementById('openOrderDetailBtn');
    if (openDetailBtn && activeOrder) {
      openDetailBtn.addEventListener('click', () => ui.openSendOrderDrawer(activeOrder.orderId));
    }

    container.querySelectorAll('.batch-collect-btn').forEach((btn) => {
      btn.addEventListener('click', () => {
        const res = store.batchCollectByCarrier(btn.dataset.carrier);
        ui.showToast(`已完成 ${btn.dataset.carrier} ${res.count} 笔订单揽收交接并发送通知`, 'success');
        renderSendView(container);
      });
    });

    document.getElementById('batchCancelTimeoutBtn').addEventListener('click', () => {
      const res = store.batchCancelTimedOutOrders();
      ui.showToast(`已自动取消 ${res.count} 笔超时未到站寄件订单`, 'success');
      renderSendView(container);
    });

    ui.createCarrierDropdown({
      triggerEl: document.getElementById('sendCarrierTrigger'),
      listboxEl: document.getElementById('sendCarrierListbox'),
      options: [
        { value: 'ALL', label: '全部快递公司', icon: null },
        ...store.CARRIER_NAMES.map((name) => ({ value: name, label: name, icon: store.CARRIER_ICONS[name] }))
      ],
      initialValue: s.carrier,
      placeholder: '全部快递公司',
      onSelect: (val) => {
        s.carrier = val;
        renderSendTable();
      }
    });

    document.getElementById('sendSearchInput').addEventListener('input', (e) => {
      s.search = e.target.value;
      renderSendTable();
    });

    document.getElementById('sendStatusRow').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-sstatus]');
      if (!btn) return;
      s.statusFilter = btn.dataset.sstatus;
      document.querySelectorAll('#sendStatusRow [data-sstatus]').forEach((b) => b.classList.toggle('is-active', b === btn));
      renderSendTable();
    });

    function renderSendTable() {
      const q = s.search.trim().toLowerCase();
      const rows = store.sendOrders.filter((o) => {
        if (s.statusFilter !== 'ALL' && String(o.orderStatus) !== s.statusFilter) return false;
        if (s.carrier !== 'ALL' && o.carrierName !== s.carrier) return false;
        if (q) {
          const hay = `${o.sendCode} ${o.waybillNo || ''} ${o.senderName} ${o.senderMobile} ${o.carrierName}`.toLowerCase();
          if (!hay.includes(q)) return false;
        }
        return true;
      });
      document.getElementById('sendTableCount').textContent = String(rows.length);

      document.getElementById('sendTableBody').innerHTML = rows.map((o) => {
        const cls = o.orderStatus === 2 ? 'is-dispatched' : (o.orderStatus === 1 ? 'is-instock' : (o.orderStatus >= 3 ? 'is-hazard' : 'is-verify'));
        const verifySummary = o.inspectionResult === 0
          ? '<span class="status-badge is-hazard">验视不通过</span>'
          : (o.identityResult === 1 && o.inspectionResult === 1 ? '<span class="status-badge is-dispatched">实名/验视通过</span>' : '<span class="status-badge is-intact">待到站核验</span>');
        return `
          <tr>
            <td><button type="button" class="pickup-code-link" data-sact="select" data-id="${u.escapeHtml(o.orderId)}">${u.escapeHtml(o.sendCode)}</button></td>
            <td><div class="cell-stack"><span class="mono">${u.escapeHtml(o.waybillNo || '待支付生成')}</span><span class="cell-sub">${u.renderCarrierHtml(o.carrierName)}</span></div></td>
            <td><div class="cell-stack"><span>${u.escapeHtml(o.senderName)} · <span class="mono">${u.escapeHtml(o.senderMobile)}</span></span><span class="cell-sub">${u.escapeHtml(o.itemType)}</span></div></td>
            <td class="route-stack"><div class="cell-stack"><span>寄自 ${u.escapeHtml(o.originAddress || '下沙校区站')}</span><span class="cell-sub">寄往 ${u.escapeHtml(o.receiverAddress)}</span></div></td>
            <td class="mono">${o.actualWeight !== null ? `${o.actualWeight.toFixed(2)} kg / ¥${o.actualFee.toFixed(2)}` : `估 ¥${(o.estimatedFee ?? 0).toFixed(2)}`}</td>
            <td>${verifySummary}</td>
            <td><span class="status-badge ${cls}">${u.escapeHtml(store.ORDER_STATUS_LABEL[o.orderStatus])}</span></td>
            <td class="col-actions">
              <div class="row-actions">
                <button type="button" class="table-action-btn" data-sact="select" data-id="${u.escapeHtml(o.orderId)}">办理</button>
                <button type="button" class="table-action-btn" data-sact="detail" data-id="${u.escapeHtml(o.orderId)}">详情</button>
              </div>
            </td>
          </tr>
        `;
      }).join('');
    }

    document.getElementById('sendTableBody').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-sact]');
      if (!btn) return;
      const id = btn.dataset.id;
      const act = btn.dataset.sact;
      if (act === 'select') {
        s.selectedOrderId = id;
        renderSendView(container);
      } else if (act === 'detail') {
        ui.openSendOrderDrawer(id);
      } else if (act === 'waybill') {
        const o = store.sendOrders.find((x) => x.orderId === id);
        if (o) ui.openPrintModal('waybill', o);
      }
    });

    renderSendTable();
    ui.probeSlotImages(container);
  }

  // ========================================================================
  // 6. View: #exception — 异常件调查处理
  // ========================================================================

  function renderExceptionView(container, routeParams = {}) {
    const store = HduApp.store;
    const u = HduApp.util;
    const ui = HduApp.ui;
    const s = adminUi.exception;

    if (routeParams.presetParcelId) {
      s.selectedParcelId = routeParams.presetParcelId;
    }

    const exceptionList = store.parcels.filter((p) => p.exceptionType !== null);
    if (!s.selectedParcelId || !store.parcels.some((p) => p.parcelId === s.selectedParcelId)) {
      s.selectedParcelId = exceptionList[0]?.parcelId || store.parcels[0]?.parcelId || '';
    }
    const activeParcel = store.parcels.find((p) => p.parcelId === s.selectedParcelId) || null;
    const photos = activeParcel ? store.getParcelPhotos(activeParcel.parcelId) : [];
    const pickupRec = activeParcel ? store.getPickupRecord(activeParcel.parcelId) : null;

    const pendingCount = exceptionList.filter((p) => p.exceptionStatus === 0 || p.exceptionStatus === 1).length;
    const completedCount = exceptionList.filter((p) => p.exceptionStatus === 2 || p.exceptionStatus === 3).length;
    const unlinkedParcels = store.parcels.filter((p) => !p.recipientId);

    ui.setBanner('异常件处理', [
      { label: '处理中', value: pendingCount, unit: '件' },
      { label: '已完成', value: completedCount, unit: '件' }
    ]);

    const presetType = routeParams.presetType ?? (activeParcel?.exceptionType ?? 0);
    const activeStatus = activeParcel?.exceptionStatus ?? 0;

    container.innerHTML = `
      <section class="workbench-grid" aria-label="异常调查建档与影像比对">
        <article class="sheet" data-reveal style="--reveal-index: 0">
          <div class="sheet-header">
            <h2>异常调查与责任认定</h2>
          </div>

          <div class="field-group" style="margin-bottom: 12px;">
            <label class="field-label" for="excParcelSelect">选择包裹工单（含全库切换新增登记）</label>
            <select id="excParcelSelect" class="input-ctrl mono">
              ${store.parcels.map((p) => `
                <option value="${u.escapeHtml(p.parcelId)}" ${p.parcelId === s.selectedParcelId ? 'selected' : ''}>
                  ${u.escapeHtml(p.pickupCode)} · ${u.escapeHtml(p.carrierName)} · ${p.exceptionType !== null ? `[${store.EXCEPTION_STATUS_LABEL[p.exceptionStatus]}]` : '[新建异常登记]'}
                </option>
              `).join('')}
            </select>
          </div>

          ${activeParcel ? `
            <form id="exceptionForm" class="inbound-form" novalidate>
              <div class="form-row-2">
                <div class="field-group">
                  <label class="field-label" for="excTypeSelect">异常类型</label>
                  <select id="excTypeSelect" class="input-ctrl">
                    ${Object.entries(store.EXCEPTION_TYPE_LABEL).map(([k, v]) => `
                      <option value="${k}" ${Number(presetType) === Number(k) ? 'selected' : ''}>${v}</option>
                    `).join('')}
                  </select>
                </div>
                <div class="field-group">
                  <label class="field-label" for="excStatusSelect">处理进度</label>
                  <select id="excStatusSelect" class="input-ctrl">
                    ${Object.entries(store.EXCEPTION_STATUS_LABEL).map(([k, v]) => `
                      <option value="${k}" ${Number(activeStatus) === Number(k) ? 'selected' : ''}>${v}</option>
                    `).join('')}
                  </select>
                </div>
              </div>

              <div class="field-group">
                <label class="field-label" for="excRespInput">责任方记录（选填）</label>
                <input id="excRespInput" class="input-ctrl" type="text" placeholder="调查查明后填写责任方及涉及环节" value="${u.escapeHtml(activeParcel.responsibleParty || '')}" />
              </div>

              <div class="field-group">
                <label class="field-label" for="excNoteInput">追加调查记录 / 处理结论</label>
                <textarea id="excNoteInput" class="input-ctrl exc-textarea" rows="3" placeholder="保留原问题描述，追加本次核实经过与结论..."></textarea>
              </div>

              <div class="field-group">
                <span class="field-label">结案联动包裹流转结果</span>
                <div class="segmented-group" id="excResolutionGroup">
                  <button type="button" class="seg-btn is-selected" data-resact="none">仅更新异常档案</button>
                  <button type="button" class="seg-btn" data-resact="outbound" ${activeParcel.parcelStatus !== 0 ? 'disabled' : ''}>联动补登出库</button>
                  <button type="button" class="seg-btn" data-resact="return" ${activeParcel.parcelStatus !== 0 ? 'disabled' : ''}>联动登记退回</button>
                </div>
              </div>

              <div class="form-actions">
                <button type="submit" class="btn btn-primary btn-block" data-magnetic>保存调查结论并通知收件人</button>
              </div>
            </form>
          ` : ''}
        </article>

        <!-- Right (7fr): Inbound Photo vs Outbound Capture Comparison + Append Log -->
        <article class="matrix-tray" data-reveal style="--reveal-index: 1" aria-label="影像存证对比与调查轨迹">
          <div class="matrix-core" data-spotlight-core>
            <img class="matrix-bg-img" data-slot="assets/images/bg-drafting-texture.png" alt="" hidden />
            <span class="reg-mark reg-tl" aria-hidden="true">+</span>
            <span class="reg-mark reg-tr" aria-hidden="true">+</span>
            <span class="reg-mark reg-bl" aria-hidden="true">+</span>
            <span class="reg-mark reg-br" aria-hidden="true">+</span>

            <div class="matrix-header">
              <h2>出入库影像对比与调查日志</h2>
              ${activeParcel ? `<span class="telemetry-badge mono">${u.escapeHtml(activeParcel.pickupCode)}</span>` : ''}
            </div>

            <div class="evidence-compare-grid spotlight-grid">
              <div class="evidence-card">
                <div class="evidence-card-head">
                  <span>入库留证照</span>
                  <span class="mono">${photos[0] ? u.escapeHtml(photos[0].photoTime.slice(5, 16)) : '无破损留图'}</span>
                </div>
                <div class="evidence-media">
                  ${photos[0] ? (
                    store.state.sampleImageAvailable
                      ? '<img class="photo-frame" src="assets/images/sample-parcel-inspection.png" alt="入库照片" />'
                      : `<svg viewBox="0 0 320 180" fill="none"><rect width="320" height="180" fill="#232A31"/><rect x="64" y="34" width="192" height="112" rx="4" fill="#C4A076"/><path d="M64 72L114 96L90 132" fill="#8C4830" stroke="#B42318" stroke-width="2"/><text x="14" y="166" fill="#B8C2CC" font-family="IBM Plex Mono, monospace" font-size="10">INBOUND BENCH CAM</text></svg>`
                  ) : '<div class="evidence-empty-box">入库外包装完好</div>'}
                </div>
              </div>

              <div class="evidence-card">
                <div class="evidence-card-head">
                  <span>出库抓拍照</span>
                  <span class="mono">${pickupRec ? u.escapeHtml(pickupRec.registerTime.slice(5, 16)) : '尚未出库'}</span>
                </div>
                <div class="evidence-media">
                  ${pickupRec && pickupRec.photoRef ? `
                    <svg viewBox="0 0 320 180" fill="none">
                      <rect width="320" height="180" fill="#1B2127" />
                      <path d="M0 45H320M0 90H320M0 135H320M80 0V180M160 0V180M240 0V180" stroke="#313A44" stroke-width="0.8" />
                      <rect x="78" y="38" width="164" height="96" rx="4" fill="#C9A882" stroke="#14181C" />
                      <rect x="172" y="54" width="52" height="28" rx="2" fill="#FFFFFF" />
                      <text x="14" y="166" fill="#B8C2CC" font-family="IBM Plex Mono, monospace" font-size="10">${u.escapeHtml(pickupRec.photoRef)}</text>
                    </svg>
                  ` : `<div class="evidence-empty-box">${pickupRec ? '后台补登出库' : '包裹仍在站内'}</div>`}
                </div>
              </div>
            </div>

            <div class="exception-log-panel">
              <div class="field-label" style="margin-bottom: 8px;">调查处理日志</div>
              <div class="exception-log-lines mono">
                ${activeParcel && activeParcel.exceptionRecord
                  ? activeParcel.exceptionRecord.split('\n').map((line) => `<div class="log-entry-row">${u.escapeHtml(line)}</div>`).join('')
                  : '<div class="log-entry-row">暂无异常调查记录，可在左侧提交建档。</div>'}
              </div>
            </div>
          </div>
        </article>
      </section>

      <section class="sheet" data-reveal style="--reveal-index: 0" aria-label="未关联账户特殊包裹认领">
        <div class="ledger-head">
          <div class="ledger-title-group">
            <h2>未关联账户特殊包裹认领</h2>
            <span class="ledger-count-pill tabular-nums">待关联 <strong>${unlinkedParcels.length}</strong> 件</span>
          </div>
        </div>

        <div class="special-claim-grid">
          <form id="verifyMobileForm" class="special-claim-card">
            <div class="carrier-batch-head"><strong>手机号验证并绑定收件人</strong></div>
            <div class="form-row-2">
              <div class="field-group">
                <label class="field-label" for="verifyMobileInput">11 位手机号</label>
                <input id="verifyMobileInput" class="input-ctrl mono" type="tel" maxlength="11" placeholder="输入待验证手机号" value="${unlinkedParcels[0] ? u.escapeHtml(unlinkedParcels[0].recipientMobile) : ''}" />
              </div>
              <div class="field-group">
                <label class="field-label" for="verifyNameInput">收件人姓名（选填）</label>
                <input id="verifyNameInput" class="input-ctrl" type="text" placeholder="可留空" />
              </div>
            </div>
            <button type="submit" class="btn btn-primary btn-block" data-magnetic>确认验证并关联包裹</button>
          </form>

          <div class="special-claim-card">
            <div class="carrier-batch-head"><strong>待认领包裹清单</strong></div>
            <div class="pile-list-mini">
              ${unlinkedParcels.length ? unlinkedParcels.map((p) => `
                <div class="pile-mini-row">
                  <span class="mono">${u.escapeHtml(p.pickupCode)}</span>
                  ${u.renderCarrierHtml(p.carrierName)}
                  <span class="mono">${u.escapeHtml(p.recipientMobile)}</span>
                  <button type="button" class="table-action-btn quick-fill-mobile" data-mob="${u.escapeHtml(p.recipientMobile)}">填入</button>
                </div>
              `).join('') : '<span class="rule-hint-line">所有包裹均已绑定收件人账户。</span>'}
            </div>
          </div>
        </div>
      </section>

      <section class="sheet panel-ledger" data-reveal style="--reveal-index: 0" aria-label="异常件调查台账">
        <div class="ledger-head">
          <div class="ledger-title-group">
            <h2>异常件台账</h2>
            <span class="ledger-count-pill tabular-nums">共 <strong>${exceptionList.length}</strong> 条</span>
          </div>
          <div class="status-filter-row" id="excStatusRow">
            <button type="button" class="filter-pill ${s.statusFilter === 'ALL' ? 'is-active' : ''}" data-estatus="ALL">全部</button>
            <button type="button" class="filter-pill ${s.statusFilter === '0' ? 'is-active' : ''}" data-estatus="0">待调查</button>
            <button type="button" class="filter-pill ${s.statusFilter === '1' ? 'is-active' : ''}" data-estatus="1">处理中</button>
            <button type="button" class="filter-pill ${s.statusFilter === '2' ? 'is-active' : ''}" data-estatus="2">已找回</button>
            <button type="button" class="filter-pill ${s.statusFilter === '3' ? 'is-active' : ''}" data-estatus="3">已结案</button>
          </div>
        </div>

        <div class="table-wrap">
          <table class="ledger-table">
            <thead>
              <tr>
                <th>取件码</th>
                <th>快递单号 / 快递公司</th>
                <th>异常类型</th>
                <th>处理进度</th>
                <th>责任方</th>
                <th>包裹流转状态</th>
                <th class="col-actions">操作</th>
              </tr>
            </thead>
            <tbody id="excTableBody"></tbody>
          </table>
        </div>
      </section>
    `;

    let resolutionAction = 'none';
    document.getElementById('excParcelSelect').addEventListener('change', (e) => {
      s.selectedParcelId = e.target.value;
      renderExceptionView(container);
    });

    document.getElementById('excResolutionGroup')?.addEventListener('click', (e) => {
      const btn = e.target.closest('[data-resact]');
      if (!btn || btn.disabled) return;
      resolutionAction = btn.dataset.resact;
      document.querySelectorAll('#excResolutionGroup [data-resact]').forEach((b) => b.classList.toggle('is-selected', b === btn));
    });

    document.getElementById('exceptionForm')?.addEventListener('submit', (e) => {
      e.preventDefault();
      if (!activeParcel) return;
      const res = store.upsertException(activeParcel.parcelId, {
        exceptionType: document.getElementById('excTypeSelect').value,
        exceptionStatus: document.getElementById('excStatusSelect').value,
        note: document.getElementById('excNoteInput').value,
        responsibleParty: document.getElementById('excRespInput').value,
        resolutionAction
      });
      if (!res.ok) {
        ui.showToast(res.message, 'error');
        return;
      }
      ui.showToast(`已保存异常调查记录${res.linkedMsg}，结果通知已发送`, 'success');
      renderExceptionView(container);
    });

    document.getElementById('excStatusRow').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-estatus]');
      if (!btn) return;
      s.statusFilter = btn.dataset.estatus;
      document.querySelectorAll('#excStatusRow [data-estatus]').forEach((b) => b.classList.toggle('is-active', b === btn));
      renderExcTable();
    });

    function renderExcTable() {
      const rows = exceptionList.filter((p) => s.statusFilter === 'ALL' || String(p.exceptionStatus) === s.statusFilter);
      document.getElementById('excTableBody').innerHTML = rows.map((p) => {
        const stCls = p.exceptionStatus === 3 ? 'is-returned' : (p.exceptionStatus === 2 ? 'is-dispatched' : (p.exceptionStatus === 0 ? 'is-hazard' : 'is-verify'));
        return `
          <tr>
            <td><button type="button" class="pickup-code-link" data-eact="select" data-id="${u.escapeHtml(p.parcelId)}">${u.escapeHtml(p.pickupCode)}</button></td>
            <td><div class="cell-stack"><span class="mono">${u.escapeHtml(p.waybillNo)}</span><span class="cell-sub">${u.renderCarrierHtml(p.carrierName)}</span></div></td>
            <td><span class="status-badge is-hazard">${u.escapeHtml(store.EXCEPTION_TYPE_LABEL[p.exceptionType])}</span></td>
            <td><span class="status-badge ${stCls}">${u.escapeHtml(store.EXCEPTION_STATUS_LABEL[p.exceptionStatus])}</span></td>
            <td>${u.escapeHtml(p.responsibleParty || '调查认定中')}</td>
            <td>${u.escapeHtml(store.PARCEL_STATUS_LABEL[p.parcelStatus])}</td>
            <td class="col-actions">
              <div class="row-actions">
                <button type="button" class="table-action-btn is-accent-btn" data-eact="select" data-id="${u.escapeHtml(p.parcelId)}">续记调查</button>
                <button type="button" class="table-action-btn" data-eact="detail" data-id="${u.escapeHtml(p.parcelId)}">完整档案</button>
              </div>
            </td>
          </tr>
        `;
      }).join('');
    }

    document.getElementById('excTableBody').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-eact]');
      if (!btn) return;
      if (btn.dataset.eact === 'select') {
        s.selectedParcelId = btn.dataset.id;
        renderExceptionView(container);
      } else {
        ui.openParcelDrawer(btn.dataset.id);
      }
    });

    container.querySelectorAll('.quick-fill-mobile').forEach((btn) => {
      btn.addEventListener('click', () => {
        document.getElementById('verifyMobileInput').value = btn.dataset.mob;
      });
    });

    document.getElementById('verifyMobileForm')?.addEventListener('submit', (e) => {
      e.preventDefault();
      const res = store.registerOrVerifyUserMobile(
        document.getElementById('verifyMobileInput').value,
        document.getElementById('verifyNameInput').value
      );
      if (!res.ok) {
        ui.showToast(res.message, 'error');
        return;
      }
      ui.showToast(
        `${res.isNew ? '已创建用户账户' : '已核验现有账户'}，成功关联 ${res.linkedCount} 件特殊包裹`,
        'success'
      );
      renderExceptionView(container);
    });

    renderExcTable();
    ui.probeSlotImages(container);
  }

  // ========================================================================
  // 7. View: #masterdata — 货架库位与资费标准维护
  // ========================================================================

  function renderMasterdataView(container) {
    const store = HduApp.store;
    const u = HduApp.util;
    const ui = HduApp.ui;
    const s = adminUi.masterdata;

    const totalShelves = new Set(store.shelfLocations.map((b) => b.shelfNo)).size;
    const enabledTariffs = store.tariffStandards.filter((t) => t.isEnabled).length;

    ui.setBanner('基础配置', [
      { label: '货架数', value: totalShelves, unit: '组' },
      { label: '总包裹数', value: store.parcels.length, unit: '件' },
      { label: '启用资费', value: enabledTariffs, unit: '条' }
    ]);

    const editingTariff = s.editingTariffId
      ? store.tariffStandards.find((t) => t.tariffId === s.editingTariffId)
      : null;

    container.innerHTML = `
      <section class="workbench-grid" aria-label="货架库位维护">
        <article class="sheet" data-reveal style="--reveal-index: 0">
          <div class="sheet-header">
            <h2>货架库位设置</h2>
          </div>

          <form id="shelfMaintainForm" class="inbound-form" novalidate>
            <div class="form-row-2">
              <div class="field-group">
                <label class="field-label" for="cfgShelfNo">货架号（S / M / L）</label>
                <input id="cfgShelfNo" class="input-ctrl mono" type="text" placeholder="如 S05 / M04" value="S01" />
              </div>
              <div class="field-group">
                <label class="field-label" for="cfgLayerNo">层号（正整数）</label>
                <input id="cfgLayerNo" class="input-ctrl mono" type="number" min="1" max="8" value="4" />
              </div>
            </div>

            <div class="form-row-2">
              <div class="field-group">
                <label class="field-label" for="cfgSizeCat">适用尺寸</label>
                <select id="cfgSizeCat" class="input-ctrl">
                  <option value="小件">小件（S区）</option>
                  <option value="中件">中件（M区）</option>
                  <option value="大件">大件（L区）</option>
                </select>
              </div>
              <div class="field-group">
                <label class="field-label" for="cfgStoredCount">当前存放件数</label>
                <input id="cfgStoredCount" class="input-ctrl mono" type="number" min="0" value="6" />
              </div>
            </div>

            <p class="rule-hint-line">点击右侧库位可快速回填编辑。</p>

            <div class="form-actions">
              <button type="submit" class="btn btn-primary btn-block" data-magnetic>保存库位设置</button>
              <button id="deleteBayBtn" class="btn btn-outline btn-danger-ghost btn-block" type="button" data-magnetic>删除选定空库位</button>
            </div>
          </form>
        </article>

        <article class="matrix-tray" data-reveal style="--reveal-index: 1" aria-label="货架库位配置矩阵">
          <div class="matrix-core" data-spotlight-core>
            <img class="matrix-bg-img" data-slot="assets/images/bg-drafting-texture.png" alt="" hidden />
            <span class="reg-mark reg-tl" aria-hidden="true">+</span>
            <span class="reg-mark reg-tr" aria-hidden="true">+</span>
            <span class="reg-mark reg-bl" aria-hidden="true">+</span>
            <span class="reg-mark reg-br" aria-hidden="true">+</span>

            <div class="matrix-header">
              <h2>货架库位图</h2>
              <div class="segmented-group" id="cfgZoneTabs">
                <button type="button" class="seg-btn ${s.selectedZone === 'S' ? 'is-selected' : ''}" data-czone="S">S区 小件</button>
                <button type="button" class="seg-btn ${s.selectedZone === 'M' ? 'is-selected' : ''}" data-czone="M">M区 中件</button>
                <button type="button" class="seg-btn ${s.selectedZone === 'L' ? 'is-selected' : ''}" data-czone="L">L区 大件</button>
              </div>
            </div>

            <div id="cfgShelfMatrix" class="shelf-matrix-zones"></div>
          </div>
        </article>
      </section>

      <!-- Bottom: Tariff Standard Table & Editor -->
      <section class="sheet panel-ledger" data-reveal style="--reveal-index: 0" aria-label="寄件资费标准维护">
        <div class="ledger-head">
          <div class="ledger-title-group">
            <h2>资费标准维护</h2>
            <span class="ledger-count-pill tabular-nums">共 <strong>${store.tariffStandards.length}</strong> 条</span>
          </div>
        </div>

        <form id="tariffForm" class="tariff-inline-form" novalidate>
          <div class="field-group">
            <label class="field-label" id="tariffCarrierLabel" for="tariffCarrierTrigger">快递公司</label>
            <div class="carrier-select">
              <input type="hidden" id="tariffCarrierVal" value="${u.escapeHtml(editingTariff ? editingTariff.carrierName : '顺丰速运')}" />
              <button type="button" id="tariffCarrierTrigger" class="carrier-select-trigger input-ctrl" aria-haspopup="listbox" aria-expanded="false">
                <span class="carrier-trigger-content"></span>
                <svg class="select-chevron" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round"><polyline points="6 9 12 15 18 9" /></svg>
              </button>
              <ul id="tariffCarrierListbox" class="carrier-dropdown" role="listbox" hidden></ul>
            </div>
          </div>
          <div class="field-group">
            <label class="field-label" for="tariffCondInput">适用条件</label>
            <input id="tariffCondInput" class="input-ctrl" type="text" placeholder="适用地区与业务范围" value="${u.escapeHtml(editingTariff ? editingTariff.applyCondition : '')}" />
          </div>
          <div class="field-group">
            <label class="field-label" for="tariffRuleInput">计费标准说明</label>
            <input id="tariffRuleInput" class="input-ctrl" type="text" placeholder="如 首重 1kg 8.00 元，续重 3.00 元/kg" value="${u.escapeHtml(editingTariff ? editingTariff.billingRule : '')}" />
          </div>
          <div class="field-group">
            <label class="field-label" for="tariffBaseInput">首重 / 续重（元）</label>
            <div class="dual-mini-inputs">
              <input id="tariffBaseInput" class="input-ctrl mono" type="number" step="0.5" min="0" value="${editingTariff ? editingTariff.baseFee : 10}" />
              <input id="tariffStepInput" class="input-ctrl mono" type="number" step="0.5" min="0" value="${editingTariff ? editingTariff.stepFee : 3}" />
            </div>
          </div>
          <div class="tariff-form-btns">
            <button type="submit" class="btn btn-primary" data-magnetic>${editingTariff ? '发布新版资费' : '新增资费'}</button>
            ${editingTariff ? '<button id="cancelEditTariffBtn" class="btn btn-outline" type="button">取消编辑</button>' : ''}
          </div>
        </form>

        <div class="table-wrap">
          <table class="ledger-table">
            <thead>
              <tr>
                <th>资费编号</th>
                <th>快递公司</th>
                <th>适用条件</th>
                <th>计费标准</th>
                <th>首重 / 续重</th>
                <th>启用状态</th>
                <th class="col-actions">操作</th>
              </tr>
            </thead>
            <tbody>
              ${store.tariffStandards.map((t) => `
                <tr>
                  <td class="mono">#${t.tariffId}</td>
                  <td>${u.renderCarrierHtml(t.carrierName)}</td>
                  <td class="wrap-cell">${u.escapeHtml(t.applyCondition)}</td>
                  <td class="wrap-cell">${u.escapeHtml(t.billingRule)}</td>
                  <td class="mono">¥${t.baseFee.toFixed(2)} / +¥${t.stepFee.toFixed(2)}</td>
                  <td>${t.isEnabled ? '<span class="status-badge is-dispatched">启用中</span>' : '<span class="status-badge is-returned">已停用</span>'}</td>
                  <td class="col-actions">
                    <div class="row-actions">
                      <button type="button" class="table-action-btn" data-tact="edit" data-id="${t.tariffId}">编辑/升版</button>
                      <button type="button" class="table-action-btn" data-tact="toggle" data-id="${t.tariffId}">${t.isEnabled ? '停用' : '启用'}</button>
                    </div>
                  </td>
                </tr>
              `).join('')}
            </tbody>
          </table>
        </div>
      </section>
    `;

    function renderCfgMatrix() {
      const zoneBays = store.shelfLocations.filter((b) => store.getZoneOfShelf(b.shelfNo) === s.selectedZone);
      const shelfNames = Array.from(new Set(zoneBays.map((b) => b.shelfNo))).sort();
      document.getElementById('cfgShelfMatrix').innerHTML = `
        <div class="rack-grid">
          ${shelfNames.map((sn) => {
            const layers = zoneBays.filter((b) => b.shelfNo === sn).sort((a, b) => b.layerNo - a.layerNo);
            return `
              <div class="rack-column">
                <div class="rack-head"><span class="rack-code">${u.escapeHtml(sn)}</span></div>
                <div class="rack-layers">
                  ${layers.map((bay) => {
                    const pct = Math.min(100, Math.round((bay.storedCount / Math.max(1, bay.capacityHint)) * 100));
                    const tier = store.getLoadTier(bay.storedCount, bay.capacityHint);
                    return `
                      <button type="button" class="bay-layer-btn" data-cshelf="${u.escapeHtml(bay.shelfNo)}" data-clayer="${bay.layerNo}">
                        <span class="bay-layer-top"><span class="bay-layer-label">L${bay.layerNo}</span><span class="bay-layer-count tabular-nums">${bay.storedCount} 件</span></span>
                        <span class="bay-gauge-track"><span class="bay-gauge-fill ${tier}" style="width:${pct}%"></span></span>
                      </button>
                    `;
                  }).join('')}
                </div>
              </div>
            `;
          }).join('')}
        </div>
      `;
      ui.refreshSpotlights();
    }

    document.getElementById('cfgZoneTabs').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-czone]');
      if (!btn) return;
      s.selectedZone = btn.dataset.czone;
      document.querySelectorAll('#cfgZoneTabs [data-czone]').forEach((b) => b.classList.toggle('is-selected', b === btn));
      renderCfgMatrix();
    });

    document.getElementById('cfgShelfMatrix').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-cshelf]');
      if (!btn) return;
      const bay = store.findShelf(btn.dataset.cshelf, Number(btn.dataset.clayer));
      if (!bay) return;
      document.getElementById('cfgShelfNo').value = bay.shelfNo;
      document.getElementById('cfgLayerNo').value = String(bay.layerNo);
      document.getElementById('cfgSizeCat').value = bay.sizeCategory || '小件';
      document.getElementById('cfgStoredCount').value = String(bay.storedCount);
      ui.showToast(`已选中 ${bay.shelfNo} 第 ${bay.layerNo} 层，可修改库位参数`, 'info');
    });

    document.getElementById('shelfMaintainForm').addEventListener('submit', (e) => {
      e.preventDefault();
      const res = store.saveShelfBay({
        shelfNo: document.getElementById('cfgShelfNo').value,
        layerNo: document.getElementById('cfgLayerNo').value,
        sizeCategory: document.getElementById('cfgSizeCat').value,
        storedCount: document.getElementById('cfgStoredCount').value
      });
      ui.showToast(
        res.ok ? `${res.updated ? '已更新库位' : '已新增库位'} ${res.bay.shelfNo} 第 ${res.bay.layerNo} 层` : res.message,
        res.ok ? 'success' : 'error'
      );
      if (res.ok) renderMasterdataView(container);
    });

    document.getElementById('deleteBayBtn').addEventListener('click', () => {
      const shelfNo = document.getElementById('cfgShelfNo').value.trim().toUpperCase();
      const layerNo = Number(document.getElementById('cfgLayerNo').value);
      const res = store.deleteShelfBay(shelfNo, layerNo);
      ui.showToast(res.ok ? `已删除空库位 ${shelfNo} 第 ${layerNo} 层` : res.message, res.ok ? 'success' : 'error');
      if (res.ok) renderMasterdataView(container);
    });

    ui.createCarrierDropdown({
      triggerEl: document.getElementById('tariffCarrierTrigger'),
      listboxEl: document.getElementById('tariffCarrierListbox'),
      options: store.CARRIER_NAMES.map((name) => ({ value: name, label: name, icon: store.CARRIER_ICONS[name] })),
      initialValue: editingTariff ? editingTariff.carrierName : '顺丰速运',
      placeholder: '选择快递公司',
      onSelect: (val) => {
        document.getElementById('tariffCarrierVal').value = val;
      }
    });

    document.getElementById('tariffForm').addEventListener('submit', (e) => {
      e.preventDefault();
      const res = store.saveTariffStandard({
        tariffId: s.editingTariffId,
        carrierName: document.getElementById('tariffCarrierVal').value,
        applyCondition: document.getElementById('tariffCondInput').value,
        billingRule: document.getElementById('tariffRuleInput').value,
        baseFee: document.getElementById('tariffBaseInput').value,
        stepFee: document.getElementById('tariffStepInput').value,
        isEnabled: true
      });
      if (!res.ok) {
        ui.showToast(res.message, 'error');
        return;
      }
      s.editingTariffId = null;
      ui.showToast(res.versioned ? '已发布新版资费，并自动保留历史订单引用的旧版标准' : '资费标准已保存生效', 'success');
      renderMasterdataView(container);
    });

    document.getElementById('cancelEditTariffBtn')?.addEventListener('click', () => {
      s.editingTariffId = null;
      renderMasterdataView(container);
    });

    container.querySelectorAll('[data-tact]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const id = Number(btn.dataset.id);
        if (btn.dataset.tact === 'edit') {
          s.editingTariffId = id;
          renderMasterdataView(container);
        } else {
          store.toggleTariffEnabled(id);
          ui.showToast('已切换资费标准启用状态', 'info');
          renderMasterdataView(container);
        }
      });
    });

    renderCfgMatrix();
    ui.probeSlotImages(container);
  }

  // ========================================================================
  // 8. View: #accounts — 账户与人员权限（operator & user_account）
  // ========================================================================

  function renderAccountsView(container) {
    const store = HduApp.store;
    const u = HduApp.util;
    const ui = HduApp.ui;
    const s = adminUi.accounts;

    const currentOp = store.getCurrentOperator();

    ui.setBanner('账户与权限', [
      { label: '工作人员', value: store.operators.length, unit: '人' },
      { label: '用户账户', value: store.userAccounts.length, unit: '人' }
    ]);

    container.innerHTML = `
      <section class="workbench-grid" aria-label="工作人员权限与用户手机号关联">
        <article class="sheet" data-reveal style="--reveal-index: 0">
          <div class="sheet-header">
            <h2>工作人员权限管理</h2>
          </div>

          <div class="operator-list">
            ${store.operators.map((op) => {
              const isCurr = op.operId === currentOp.operId;
              return `
                <div class="operator-row-card ${isCurr ? 'is-current-op' : ''}">
                  <div class="operator-row-left">
                    <span class="operator-avatar">${u.escapeHtml(op.operName.slice(0, 1))}</span>
                    <div>
                      <div><strong>${u.escapeHtml(op.operName)}</strong> <span class="mono cell-sub">${u.escapeHtml(op.operId)}</span></div>
                      <div class="cell-sub">${u.escapeHtml(op.role)}</div>
                    </div>
                  </div>
                  <button type="button" class="btn ${isCurr ? 'btn-primary' : 'btn-outline'} btn-sm switch-op-btn" data-opid="${u.escapeHtml(op.operId)}" ${isCurr ? 'disabled' : ''}>
                    ${isCurr ? '当前执勤' : '切换上岗'}
                  </button>
                </div>
              `;
            }).join('')}
          </div>

          <form id="addOperatorForm" class="assist-refusal-box" style="margin-top: 14px;">
            <div class="field-label" style="margin-bottom: 6px;">新增后台工作人员</div>
            <div class="assist-row">
              <input id="newOperNameInput" class="input-ctrl" type="text" placeholder="输入工作人员姓名" />
              <button type="submit" class="btn btn-outline btn-sm">添加授权</button>
            </div>
          </form>
        </article>

        <article class="matrix-tray" data-reveal style="--reveal-index: 1" aria-label="用户账户创建与权限说明">
          <div class="matrix-core" data-spotlight-core>
            <img class="matrix-bg-img" data-slot="assets/images/bg-drafting-texture.png" alt="" hidden />
            <span class="reg-mark reg-tl" aria-hidden="true">+</span>
            <span class="reg-mark reg-tr" aria-hidden="true">+</span>
            <span class="reg-mark reg-bl" aria-hidden="true">+</span>
            <span class="reg-mark reg-br" aria-hidden="true">+</span>

            <div class="matrix-header">
              <h2>用户账户创建与权限概览</h2>
            </div>

            <div class="account-verify-grid spotlight-grid">
              <form id="createAccountForm" class="carrier-batch-card">
                <div class="carrier-batch-head"><strong>新增用户账户</strong></div>
                <div class="field-group">
                  <label class="field-label" for="newAccountMobileInput">11 位主手机号</label>
                  <input id="newAccountMobileInput" class="input-ctrl mono" type="tel" maxlength="11" placeholder="输入11位手机号" />
                </div>
                <div class="field-group">
                  <label class="field-label" for="newAccountNameInput">用户姓名（选填）</label>
                  <input id="newAccountNameInput" class="input-ctrl" type="text" placeholder="可留空" />
                </div>
                <button type="submit" class="btn btn-primary btn-block" data-magnetic>创建用户账户</button>
              </form>

              <div class="carrier-batch-card">
                <div class="carrier-batch-head"><strong>终端角色权限说明</strong></div>
                <div class="zone-stat-rows">
                  <div class="zone-stat-item"><span>驿站操作员</span><strong class="mono">出入库 · 异常 · 配置</strong></div>
                  <div class="zone-stat-item"><span>普通用户端</span><strong class="mono">查取件 · 寄件 · 拒收</strong></div>
                  <div class="zone-stat-item"><span>自助出库机</span><strong class="mono">身份码核验 · 自助拍照</strong></div>
                </div>
              </div>
            </div>

            <div class="bay-telemetry-bar">
              <div class="bay-telemetry-left">
                <span class="telemetry-badge mono">权限隔离</span>
                <span class="bay-telemetry-text">工作人员权限与普通用户账户严格分离，手机号换绑保留原有历史记录</span>
              </div>
            </div>
          </div>
        </article>
      </section>

      <section class="sheet panel-ledger" data-reveal style="--reveal-index: 0" aria-label="用户账户台账">
        <div class="ledger-head">
          <div class="ledger-title-group">
            <h2>用户账户台账</h2>
            <span class="ledger-count-pill tabular-nums">共 <strong>${store.userAccounts.length}</strong> 人</span>
          </div>
          <div class="search-box">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="11" cy="11" r="8" /><line x1="21" y1="21" x2="16.65" y2="16.65" /></svg>
            <input id="accSearchInput" class="search-input" type="search" placeholder="用户编号 / 姓名 / 手机号" value="${u.escapeHtml(s.search)}" />
          </div>
        </div>

        <div class="table-wrap">
          <table class="ledger-table">
            <thead>
              <tr>
                <th>用户编号</th>
                <th>主手机号</th>
                <th>用户姓名</th>
                <th>在库关联包裹</th>
                <th>寄件订单</th>
                <th>注册时间</th>
                <th class="col-actions">手机号换绑</th>
              </tr>
            </thead>
            <tbody id="accTableBody"></tbody>
          </table>
        </div>
      </section>
    `;

    container.querySelectorAll('.switch-op-btn').forEach((btn) => {
      btn.addEventListener('click', () => {
        store.setCurrentOperator(btn.dataset.opid);
        ui.refreshTopbarOperator();
        ui.showToast(`已切换当前执勤人员为 ${store.getCurrentOperator().operName}`, 'success');
        renderAccountsView(container);
      });
    });

    document.getElementById('addOperatorForm').addEventListener('submit', (e) => {
      e.preventDefault();
      const res = store.addOperator(document.getElementById('newOperNameInput').value);
      ui.showToast(res.ok ? `已新增工作人员 ${res.operator.operName} (${res.operator.operId})` : res.message, res.ok ? 'success' : 'error');
      if (res.ok) renderAccountsView(container);
    });

    document.getElementById('createAccountForm').addEventListener('submit', (e) => {
      e.preventDefault();
      const res = store.registerOrVerifyUserMobile(
        document.getElementById('newAccountMobileInput').value,
        document.getElementById('newAccountNameInput').value
      );
      if (!res.ok) {
        ui.showToast(res.message, 'error');
        return;
      }
      ui.showToast(`${res.isNew ? '已创建用户账户' : '账户已存在并已核验'} ${res.account.userId}`, 'success');
      renderAccountsView(container);
    });

    document.getElementById('accSearchInput').addEventListener('input', (e) => {
      s.search = e.target.value;
      renderAccTable();
    });

    function renderAccTable() {
      const q = s.search.trim().toLowerCase();
      const rows = store.userAccounts.filter((acc) => {
        if (!q) return true;
        return `${acc.userId} ${acc.userName || ''} ${acc.mobile}`.toLowerCase().includes(q);
      });

      document.getElementById('accTableBody').innerHTML = rows.map((acc) => {
        const myParcels = store.parcels.filter((p) => p.recipientId === acc.userId).length;
        const myOrders = store.sendOrders.filter((o) => o.senderId === acc.userId).length;
        return `
          <tr>
            <td class="mono">${u.escapeHtml(acc.userId)}</td>
            <td class="mono">${u.escapeHtml(acc.mobile)}</td>
            <td>${acc.userName ? u.escapeHtml(acc.userName) : '-'}</td>
            <td class="mono">${myParcels} 件</td>
            <td class="mono">${myOrders} 单</td>
            <td class="mono">${u.escapeHtml(acc.createdAt.slice(0, 16))}</td>
            <td class="col-actions">
              <div class="row-actions">
                <input type="tel" maxlength="11" class="input-ctrl mono rebind-input" data-uid="${u.escapeHtml(acc.userId)}" placeholder="输入新11位手机号" />
                <button type="button" class="table-action-btn rebind-btn" data-uid="${u.escapeHtml(acc.userId)}">换绑</button>
              </div>
            </td>
          </tr>
        `;
      }).join('');
    }

    document.getElementById('accTableBody').addEventListener('click', (e) => {
      const btn = e.target.closest('.rebind-btn');
      if (!btn) return;
      const uid = btn.dataset.uid;
      const ip = document.querySelector(`.rebind-input[data-uid="${uid}"]`);
      const res = store.rebindUserMobile(uid, ip ? ip.value : '');
      ui.showToast(res.ok ? `已换绑至 ${res.account.mobile}，原有记录与 ${res.linkedCount} 件关联均保持连续` : res.message, res.ok ? 'success' : 'error');
      if (res.ok) renderAccountsView(container);
    });

    renderAccTable();
    ui.probeSlotImages(container);
  }

  HduApp.viewsAdmin = {
    send: renderSendView,
    exception: renderExceptionView,
    masterdata: renderMasterdataView,
    accounts: renderAccountsView
  };
})();
