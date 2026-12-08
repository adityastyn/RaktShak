/**
 * inventoryGrid.js — 8×4 Blood Type & Component Matrix Component
 *
 * Renders the 32 inventory slots for the selected hospital node.
 * Columns: B+, O+, A+, AB+, O-, B-, A-, AB- (India/Mumbai prevalence order)
 * Rows: WB, PRBC, PLT, FFP
 */

import { store } from '../state.js';
import { getHospitalInventory, claimUnits } from '../api.js';

const BLOOD_TYPES = [
  { type: 'B+',  pct: '31.5%' },
  { type: 'O+',  pct: '30.0%' },
  { type: 'A+',  pct: '22.5%' },
  { type: 'AB+', pct: '8.0%' },
  { type: 'O-',  pct: '3.5%' },
  { type: 'B-',  pct: '2.5%' },
  { type: 'A-',  pct: '1.5%' },
  { type: 'AB-', pct: '0.5%' }
];

const COMPONENTS = [
  { id: 'WB',   name: 'Whole Blood (WB)' },
  { id: 'PRBC', name: 'Packed RBC (PRBC)' },
  { id: 'PLT',  name: 'Platelets (PLT)' },
  { id: 'FFP',  name: 'Fresh Plasma (FFP)' }
];

export function initInventoryGrid(containerEl) {
  if (!containerEl) return;

  containerEl.innerHTML = `
    <div class="inventory-section">
      <!-- Node Selector Bar -->
      <div class="hospital-filter-bar">
        <div style="flex: 1; max-width: 360px;">
          <label for="hospital-selector" style="font-size: 11px; font-weight: 700; color: #475569; text-transform: uppercase; margin-bottom: 4px; display: block;">
            Hospital Node View
          </label>
          <select id="hospital-selector" style="font-weight: 600;"></select>
        </div>
        <div style="margin-left: auto; display: flex; gap: var(--space-3); align-items: center;">
          <button id="refresh-inventory-btn" class="btn btn-secondary btn-sm">
            <span>⟳</span> Refresh Stock
          </button>
        </div>
      </div>

      <!-- 8x4 Blood Type Matrix -->
      <div class="panel">
        <div class="panel-header">
          <div>
            <h3>32-Slot Real-Time Reserve Matrix</h3>
            <span style="font-size: 12px; color: #64748B;">
              Click any cell to claim or dispense blood units
            </span>
          </div>
        </div>
        <div class="panel-body" style="padding: var(--space-5);">
          <div id="matrix-container" class="inventory-grid">
            <!-- Dynamically populated -->
          </div>

          <div class="inventory-legend">
            <span style="font-weight: 600; font-size: 11px;">Thresholds:</span>
            <div class="legend-item">
              <span class="legend-swatch" style="background: #10B981;"></span>
              <span>Healthy</span>
            </div>
            <div class="legend-item">
              <span class="legend-swatch" style="background: #64748B;"></span>
              <span>Moderate</span>
            </div>
            <div class="legend-item">
              <span class="legend-swatch" style="background: #F59E0B;"></span>
              <span>Low</span>
            </div>
            <div class="legend-item">
              <span class="legend-swatch" style="background: #EF4444;"></span>
              <span>Critical Deficit</span>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- Claim Units Modal -->
    <div id="claim-modal-overlay" class="modal-overlay">
      <div class="modal" style="width: min(440px, 92vw);">
        <div class="modal-header">
          <h2 id="claim-modal-title">Dispense Blood Units</h2>
          <button id="claim-modal-close" class="modal-close">&times;</button>
        </div>
        <div class="modal-body">
          <form id="claim-form">
            <div style="background: #F8FAFC; border: 1px solid #E2E8F0; padding: var(--space-3) var(--space-4); border-radius: var(--radius-md); margin-bottom: var(--space-4); font-size: var(--font-size-sm);">
              <div>Component: <strong id="claim-comp-display">-</strong></div>
              <div>Blood Group: <strong id="claim-type-display">-</strong></div>
              <div>Available in Stock: <strong id="claim-avail-display">0</strong> units</div>
            </div>

            <div class="form-group">
              <label for="claim-units-input">Units to Dispense</label>
              <input id="claim-units-input" type="number" min="1" value="1" required />
            </div>

            <div class="form-group">
              <label for="claim-urgency-select">Concurrency Mode</label>
              <select id="claim-urgency-select">
                <option value="ROUTINE">ROUTINE (Optimistic Lock CAS)</option>
                <option value="URGENT">URGENT (Optimistic Lock CAS)</option>
                <option value="CRITICAL">CRITICAL (Pessimistic Row Lock FOR UPDATE)</option>
              </select>
              <small style="color: #64748B; font-size: 11px; margin-top: 4px; display: block;">
                CRITICAL mode locks the database row immediately for guaranteed zero race conditions in emergency rooms.
              </small>
            </div>

            <div id="claim-error-msg" style="color: #DC2626; font-size: 12px; margin-bottom: var(--space-3); display: none;"></div>

            <div style="display: flex; gap: var(--space-2); justify-content: flex-end; margin-top: var(--space-4);">
              <button type="button" id="claim-cancel-btn" class="btn btn-secondary">Cancel</button>
              <button type="submit" id="claim-submit-btn" class="btn btn-primary">Confirm Dispense</button>
            </div>
          </form>
        </div>
      </div>
    </div>
  `;

  const selector = containerEl.querySelector('#hospital-selector');
  const refreshBtn = containerEl.querySelector('#refresh-inventory-btn');

  store.subscribe('hospitals', (hospitals) => {
    selector.innerHTML = hospitals.map(h => `
      <option value="${h.id}">${h.name} (${h.locality})</option>
    `).join('');

    const currentSelected = store.getState().selectedHospitalId;
    if (currentSelected) selector.value = String(currentSelected);
  });

  selector.addEventListener('change', async (e) => {
    const hid = Number(e.target.value);
    store.setSelectedHospitalId(hid);
    await loadInventoryForHospital(hid);
  });

  refreshBtn.addEventListener('click', async () => {
    const hid = store.getState().selectedHospitalId;
    if (hid) await loadInventoryForHospital(hid);
  });

  store.subscribe('inventory', (inventory) => {
    renderMatrix(containerEl, inventory);
    updateStats(containerEl, inventory);
  });

  setupClaimModal(containerEl);
}

export async function loadInventoryForHospital(hospitalId) {
  try {
    const items = await getHospitalInventory(hospitalId);
    store.setInventory(items);
  } catch (err) {
    console.error('Failed to load inventory for hospital', hospitalId, err);
  }
}

function renderMatrix(containerEl, inventory) {
  const matrixContainer = containerEl.querySelector('#matrix-container');
  if (!matrixContainer) return;

  let html = '';

  // Header row
  html += `<div class="grid-header-cell">Component</div>`;
  for (const bt of BLOOD_TYPES) {
    html += `
      <div class="grid-header-cell">
        <span>${bt.type}</span>
        <small>${bt.pct}</small>
      </div>
    `;
  }

  // Row by row
  for (const comp of COMPONENTS) {
    html += `<div class="grid-row-label">${comp.id}</div>`;

    for (const bt of BLOOD_TYPES) {
      const slot = inventory.find(i => i.bloodType === bt.type && (i.component === comp.id || i.component?.name === comp.id));
      const units = slot ? slot.unitsAvailable : 0;
      const status = (slot?.stockStatus || 'HEALTHY').toLowerCase();

      html += `
        <div class="inventory-cell status-${status}" 
             data-type="${bt.type}" 
             data-comp="${comp.id}" 
             data-units="${units}"
             title="${comp.name} | ${bt.type} | ${units} Available (${status.toUpperCase()})">
          <span class="cell-units">${units}</span>
          <span class="cell-label">${status}</span>
        </div>
      `;
    }
  }

  matrixContainer.innerHTML = html;

  matrixContainer.querySelectorAll('.inventory-cell').forEach(cell => {
    cell.addEventListener('click', () => {
      const type = cell.dataset.type;
      const comp = cell.dataset.comp;
      const units = Number(cell.dataset.units);
      openClaimModal(containerEl, type, comp, units);
    });
  });
}

function updateStats(containerEl, inventory) {
  let totalUnits = 0;
  let criticalCount = 0;

  for (const item of inventory) {
    totalUnits += (item.unitsAvailable || 0);
    const st = item.stockStatus;
    if (st === 'CRITICAL' || st === 'EMPTY') criticalCount++;
  }

  const statTotal = document.querySelector('#stat-total-units');
  const statCrit = document.querySelector('#stat-critical-slots');

  if (statTotal) statTotal.textContent = totalUnits.toLocaleString();
  if (statCrit) statCrit.textContent = criticalCount;
}

let activeClaimTarget = null;

function setupClaimModal(containerEl) {
  const modalOverlay = containerEl.querySelector('#claim-modal-overlay');
  const closeBtn = containerEl.querySelector('#claim-modal-close');
  const cancelBtn = containerEl.querySelector('#claim-cancel-btn');
  const form = containerEl.querySelector('#claim-form');

  const closeModal = () => {
    modalOverlay.classList.remove('open');
    activeClaimTarget = null;
  };

  closeBtn.addEventListener('click', closeModal);
  cancelBtn.addEventListener('click', closeModal);
  modalOverlay.addEventListener('click', (e) => {
    if (e.target === modalOverlay) closeModal();
  });

  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    if (!activeClaimTarget) return;

    const unitsInput = containerEl.querySelector('#claim-units-input');
    const urgencySelect = containerEl.querySelector('#claim-urgency-select');
    const errorEl = containerEl.querySelector('#claim-error-msg');
    const submitBtn = containerEl.querySelector('#claim-submit-btn');

    const units = Number(unitsInput.value);
    const urgency = urgencySelect.value;

    errorEl.style.display = 'none';
    submitBtn.disabled = true;
    submitBtn.textContent = 'Processing...';

    try {
      const res = await claimUnits(activeClaimTarget.bloodType, activeClaimTarget.component, units, urgency);

      store.updateInventorySlot(
        store.getState().selectedHospitalId,
        activeClaimTarget.bloodType,
        activeClaimTarget.component,
        res.unitsRemaining
      );

      closeModal();
    } catch (err) {
      errorEl.textContent = err.message || 'Failed to claim stock';
      errorEl.style.display = 'block';
    } finally {
      submitBtn.disabled = false;
      submitBtn.textContent = 'Confirm Dispense';
    }
  });
}

function openClaimModal(containerEl, bloodType, component, units) {
  activeClaimTarget = { bloodType, component, currentUnits: units };
  const modalOverlay = containerEl.querySelector('#claim-modal-overlay');
  containerEl.querySelector('#claim-comp-display').textContent = component;
  containerEl.querySelector('#claim-type-display').textContent = bloodType;
  containerEl.querySelector('#claim-avail-display').textContent = units;

  const unitsInput = containerEl.querySelector('#claim-units-input');
  unitsInput.value = 1;
  unitsInput.max = Math.max(1, units);

  const errorEl = containerEl.querySelector('#claim-error-msg');
  errorEl.style.display = 'none';

  modalOverlay.classList.add('open');
}
