/**
 * api.js — Fetch wrapper with Basic Auth header injection.
 *
 * All API calls go through this module so auth credentials are
 * consistently applied and errors are uniformly handled.
 */

const API_BASE = 'http://localhost:8080/raktshak';

// Auth credentials — set by login(), cleared by logout()
let _credentials = null; // { username, password, b64 }

// ── Auth ─────────────────────────────────────────────────────────────────────

export function setCredentials(username, password) {
  const b64 = btoa(`${username}:${password}`);
  _credentials = { username, password, b64 };
}

export function clearCredentials() {
  _credentials = null;
}

export function getUsername() {
  return _credentials?.username ?? null;
}

export function getAuthToken() {
  return _credentials?.b64 ?? null;
}

function authHeader() {
  if (!_credentials) throw new Error('Not authenticated');
  return { 'Authorization': `Basic ${_credentials.b64}` };
}

// ── Core fetch wrapper ────────────────────────────────────────────────────────

/**
 * @param {string} path      e.g. '/api/hospitals'
 * @param {object} [options] fetch options
 * @returns {Promise<any>}   parsed JSON response data
 * @throws {ApiError}        on HTTP errors or network failures
 */
async function call(path, options = {}) {
  const url = `${API_BASE}${path}`;
  const headers = {
    'Content-Type': 'application/json',
    'Accept':       'application/json',
    ...authHeader(),
    ...options.headers,
  };

  let response;
  try {
    response = await fetch(url, { ...options, headers });
  } catch (networkErr) {
    throw new ApiError(0, 'Network error — is the backend running?');
  }

  const contentType = response.headers.get('Content-Type') || '';
  let data;
  if (contentType.includes('application/json')) {
    data = await response.json();
  } else {
    data = await response.text();
  }

  if (!response.ok) {
    const msg = (data && data.message) ? data.message : `HTTP ${response.status}`;
    throw new ApiError(response.status, msg, data);
  }

  // Unwrap the { success: true, data: ... } envelope if present
  return (data && data.success !== undefined) ? data.data : data;
}

export class ApiError extends Error {
  constructor(status, message, body = null) {
    super(message);
    this.status = status;
    this.body   = body;
  }
}

// ── Convenience methods ───────────────────────────────────────────────────────
const get  = (path)         => call(path, { method: 'GET' });
const post = (path, body)   => call(path, { method: 'POST',  body: JSON.stringify(body) });
const put  = (path, body)   => call(path, { method: 'PUT',   body: JSON.stringify(body) });
const del  = (path)         => call(path, { method: 'DELETE' });

// ── API Endpoints ─────────────────────────────────────────────────────────────

// Hospitals
export const getHospitals      = ()   => get('/api/hospitals');
export const getHospital       = (id) => get(`/api/hospitals/${id}`);

// Inventory
export const getAllInventory       = ()   => get('/api/inventory');
export const getHospitalInventory = (id) => get(`/api/inventory/${id}`);
export const getCriticalInventory = ()   => get('/api/inventory/critical');
export const claimUnits = (bloodType, component, units, urgency = 'ROUTINE') =>
  put('/api/inventory/claim', { bloodType, component, units, urgency });

// Donor Matching
export const matchDonors = (bloodType, radiusKm = 10, maxResults = 50, urgency = 'ROUTINE') =>
  post('/api/match', { bloodType, radiusKm, maxResults, urgency });

// Blood Requests
export const getMyRequests  = ()    => get('/api/requests');
export const getAllRequests  = ()    => get('/api/requests/all');
export const getRequest     = (id)  => get(`/api/requests/${id}`);
export const createRequest  = (body) => post('/api/requests', body);
export const updateRequestStatus = (id, status) => put(`/api/requests/${id}/status`, { status });

// Alerts
export const getMyAlerts     = (limit = 50)  => get(`/api/alerts?limit=${limit}`);
export const getAllAlerts     = (limit = 100) => get(`/api/alerts/all?limit=${limit}`);
export const getUnreadAlerts = ()            => get('/api/alerts/unread');
export const getLiveAlerts   = (limit = 30)  => get(`/api/alerts/live?limit=${limit}`);
export const getSseStats     = ()            => get('/api/alerts/sse-stats');
export const acknowledgeAlert = (id)         => put(`/api/alerts/${id}/ack`, {});
