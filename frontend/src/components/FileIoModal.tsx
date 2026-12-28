import React, { useState } from 'react';
import { Download, FileCode, MapPin, Upload, X } from 'lucide-react';
import { api } from '../api';
import type { BoundingBox, LineType } from '../types';

interface FileIoModalProps {
  initialTab: 'dxf' | 'lin' | 'points';
  linetypes: LineType[];
  onClose: () => void;
  onChanged: (message: string, extents?: BoundingBox) => Promise<void>;
}

const SAMPLE_LIN = `*ZIGDASH,Custom dash-dot-dot __ . . __
A,14,-4,0,-4,0,-4
*FENCELINE,Long-short fence _____ _ _____
A,24,-5,5,-5`;

const SAMPLE_POINTS = `ID,X,Y,Z,DESC
BM-10,20,20,101.2,North Corner
BM-11,180,20,101.4,East Stake
BM-12,180,140,101.1,South Gate
BM-13,20,140,100.9,West Pier`;

export const FileIoModal: React.FC<FileIoModalProps> = ({
  initialTab,
  linetypes,
  onClose,
  onChanged,
}) => {
  const [tab, setTab] = useState<'dxf' | 'lin' | 'points'>(initialTab);
  const [dxfText, setDxfText] = useState('');
  const [dxfReplace, setDxfReplace] = useState(false);
  const [linText, setLinText] = useState(SAMPLE_LIN);
  const [ptsText, setPtsText] = useState(SAMPLE_POINTS);
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState('');

  const readFileInto = (e: React.ChangeEvent<HTMLInputElement>, setter: (v: string) => void) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => setter(String(reader.result || ''));
    reader.readAsText(file);
  };

  return (
    <div className="modal-backdrop" onClick={onClose}>
      <div className="modal-card narrow" onClick={(e) => e.stopPropagation()}>
        <div className="modal-header">
          <h2><FileCode size={16} color="#38bdf8" /> CAD Interoperability (DXF / .lin / Points)</h2>
          <button className="cad-btn icon-only" onClick={onClose}><X size={16} /></button>
        </div>

        <div className="modal-body">
          <div className="tab-bar">
            <button className={`tab-btn ${tab === 'dxf' ? 'active' : ''}`} onClick={() => { setTab('dxf'); setMsg(''); }}>
              DXF Import / Export
            </button>
            <button className={`tab-btn ${tab === 'lin' ? 'active' : ''}`} onClick={() => { setTab('lin'); setMsg(''); }}>
              Custom .lin Linetypes
            </button>
            <button className={`tab-btn ${tab === 'points' ? 'active' : ''}`} onClick={() => { setTab('points'); setMsg(''); }}>
              <MapPin size={12} style={{ verticalAlign: -2, marginRight: 4 }} />Point Files
            </button>
          </div>

          {tab === 'dxf' && (
            <div>
              <div className="info-note">
                Export cross-vendor ASCII DXF (with <code>LTYPE</code>, <code>LAYER</code>, <code>LINE</code>, <code>POINT</code>, and <code>TEXT</code>) compatible with AutoCAD, LibreCAD, and QCAD — or import a <code>.dxf</code> file below.
              </div>
              <div style={{ display: 'flex', gap: 8, marginBottom: 12 }}>
                <a
                  href="/api/dxf/export"
                  download="draftcore-drawing.dxf"
                  className="cad-btn primary"
                  style={{ textDecoration: 'none' }}
                >
                  <Download size={13} /> Export DXF
                </a>
                <label className="cad-btn outlined" style={{ cursor: 'pointer' }}>
                  <Upload size={13} /> Choose .dxf File
                  <input type="file" accept=".dxf,.txt" hidden onChange={(e) => readFileInto(e, setDxfText)} />
                </label>
              </div>
              <textarea
                className="code-textarea"
                placeholder="Paste ASCII DXF content here, or load a .dxf file above…"
                value={dxfText}
                onChange={(e) => setDxfText(e.target.value)}
              />
              <label className="check-row" style={{ marginTop: 8 }}>
                <input type="checkbox" checked={dxfReplace} onChange={(e) => setDxfReplace(e.target.checked)} />
                Replace current drawing (uncheck to merge)
              </label>
            </div>
          )}

          {tab === 'lin' && (
            <div>
              <div className="info-note">
                Import standard AutoCAD <code>.lin</code> dash/gap/dot definitions. Once imported, assign them to any layer or line in the Properties inspector.
              </div>
              <label className="cad-btn outlined" style={{ cursor: 'pointer', marginBottom: 8 }}>
                <Upload size={13} /> Upload .lin File
                <input type="file" accept=".lin,.txt" hidden onChange={(e) => readFileInto(e, setLinText)} />
              </label>
              <textarea
                className="code-textarea"
                style={{ minHeight: 110 }}
                value={linText}
                onChange={(e) => setLinText(e.target.value)}
              />
              <div style={{ marginTop: 12, maxHeight: 160, overflowY: 'auto', border: '1px solid var(--border)', borderRadius: 4 }}>
                {linetypes.map((lt) => {
                  const dashArr = (lt.pattern || []).map((v) => (Math.abs(v) < 0.01 ? '2' : String(Math.min(28, Math.abs(v) * 1.4)))).join(' ');
                  return (
                    <div className="lin-preview-row" key={lt.name}>
                      <strong style={{ fontFamily: 'var(--font-mono)', fontSize: 11 }}>{lt.name}</strong>
                      <svg width="100%" height="12" viewBox="0 0 180 12">
                        <line
                          x1="2" y1="6" x2="178" y2="6"
                          stroke="#38bdf8"
                          strokeWidth="2"
                          strokeDasharray={dashArr || undefined}
                        />
                      </svg>
                      <span style={{ color: 'var(--text-muted)', fontSize: 10, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                        {lt.custom ? 'custom' : 'built-in'} · {lt.description}
                      </span>
                    </div>
                  );
                })}
              </div>
            </div>
          )}

          {tab === 'points' && (
            <div>
              <div className="info-note">
                Import survey or control points (<code>ID,X,Y,Z,DESC</code>, <code>X,Y,Z</code>, or space-delimited <code>XYZ</code>). Imported points are indexed into spatial chunks and support OSNAP snapping.
              </div>
              <label className="cad-btn outlined" style={{ cursor: 'pointer', marginBottom: 8 }}>
                <Upload size={13} /> Upload CSV/XYZ/TXT
                <input type="file" accept=".csv,.xyz,.txt" hidden onChange={(e) => readFileInto(e, setPtsText)} />
              </label>
              <textarea
                className="code-textarea"
                value={ptsText}
                onChange={(e) => setPtsText(e.target.value)}
              />
            </div>
          )}

          {msg && (
            <div className="info-note" style={{ marginTop: 10, marginBottom: 0, borderColor: 'rgba(56,189,248,0.45)' }}>
              {msg}
            </div>
          )}
        </div>

        <div className="modal-footer">
          <button className="cad-btn outlined" onClick={onClose}>Close</button>
          {tab === 'dxf' && (
            <button
              className="cad-btn primary"
              disabled={busy || !dxfText.trim()}
              onClick={async () => {
                setBusy(true);
                try {
                  const res = await api.importDxf(dxfText, dxfReplace);
                  const summary = `Imported ${res.linesImported} lines, ${res.pointsImported} pts, ${res.annotationsImported} annotations, ${res.linetypesImported} linetypes.`;
                  setMsg(summary);
                  await onChanged(summary, res.extents);
                } catch (e: any) {
                  setMsg(`Error: ${e.message}`);
                } finally {
                  setBusy(false);
                }
              }}
            >
              Import DXF
            </button>
          )}
          {tab === 'lin' && (
            <button
              className="cad-btn primary"
              disabled={busy || !linText.trim()}
              onClick={async () => {
                setBusy(true);
                try {
                  const res = await api.importLin(linText);
                  const summary = `Parsed & loaded ${res.importedCount} custom .lin linetype(s).`;
                  setMsg(summary);
                  await onChanged(summary);
                } catch (e: any) {
                  setMsg(`Error: ${e.message}`);
                } finally {
                  setBusy(false);
                }
              }}
            >
              Load .lin Definitions
            </button>
          )}
          {tab === 'points' && (
            <button
              className="cad-btn primary"
              disabled={busy || !ptsText.trim()}
              onClick={async () => {
                setBusy(true);
                try {
                  const res = await api.importPoints(ptsText, 'POINTS');
                  const summary = `Imported ${res.importedCount} survey point(s) onto POINTS layer.`;
                  setMsg(summary);
                  await onChanged(summary, res.extents);
                } catch (e: any) {
                  setMsg(`Error: ${e.message}`);
                } finally {
                  setBusy(false);
                }
              }}
            >
              Import Points
            </button>
          )}
        </div>
      </div>
    </div>
  );
};
