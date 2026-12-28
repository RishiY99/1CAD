import React, { useEffect, useRef, useState } from 'react';
import { Sparkles, Upload, Wand2, X } from 'lucide-react';
import { api } from '../api';
import type { SketchDetectionResult } from '../types';

interface SketchModalProps {
  onClose: () => void;
  onCommit: (detection: SketchDetectionResult, layerId: string) => Promise<void>;
}

export const SketchModal: React.FC<SketchModalProps> = ({ onClose, onCommit }) => {
  const [imageData, setImageData] = useState<string>('');
  const [edgeThreshold, setEdgeThreshold] = useState(42);
  const [minLineLengthPx, setMinLineLengthPx] = useState(22);
  const [orthogonalize, setOrthogonalize] = useState(true);
  const [snapCorners, setSnapCorners] = useState(true);
  const [mode, setMode] = useState<'offline_cv' | 'vision_llm'>('offline_cv');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [result, setResult] = useState<SketchDetectionResult | null>(null);
  const [previewUrl, setPreviewUrl] = useState<string>('');
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);

  const runDetection = async (overrideImg?: string) => {
    setBusy(true);
    setError('');
    try {
      const resp = await api.detectSketch({
        imageBase64: overrideImg !== undefined ? overrideImg : imageData,
        edgeThreshold,
        minLineLengthPx,
        orthogonalize,
        snapCorners,
        mode,
      });
      setResult(resp.detection);
      setPreviewUrl(resp.previewImage);
      if (!imageData && resp.previewImage) {
        setImageData(resp.previewImage);
      }
    } catch (e: any) {
      setError(e.message || 'Detection failed');
    } finally {
      setBusy(false);
    }
  };

  useEffect(() => {
    // Load & analyze the built-in sample hand-drawn floorplan sketch immediately
    void runDetection('');
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas || !previewUrl) return;
    const img = new Image();
    img.onload = () => {
      canvas.width = img.width;
      canvas.height = img.height;
      const ctx = canvas.getContext('2d');
      if (!ctx) return;
      ctx.globalAlpha = 0.72;
      ctx.drawImage(img, 0, 0);
      ctx.globalAlpha = 1.0;

      if (result) {
        for (const inv of result.invocations) {
          const x1 = inv.nx1 * img.width;
          const y1 = inv.ny1 * img.height;
          const x2 = inv.nx2 * img.width;
          const y2 = inv.ny2 * img.height;
          ctx.strokeStyle = inv.confidence >= 0.75 ? '#06b6d4' : '#f59e0b';
          ctx.lineWidth = 2.6;
          ctx.beginPath();
          ctx.moveTo(x1, y1);
          ctx.lineTo(x2, y2);
          ctx.stroke();

          ctx.fillStyle = '#0f172a';
          ctx.strokeStyle = '#38bdf8';
          ctx.lineWidth = 1.5;
          for (const [px, py] of [[x1, y1], [x2, y2]]) {
            ctx.beginPath();
            ctx.arc(px, py, 3, 0, Math.PI * 2);
            ctx.fill();
            ctx.stroke();
          }
        }
      }
    };
    img.src = previewUrl;
  }, [previewUrl, result]);

  const handleFile = (file: File) => {
    const reader = new FileReader();
    reader.onload = () => {
      const url = String(reader.result || '');
      setImageData(url);
      void runDetection(url);
    };
    reader.readAsDataURL(file);
  };

  return (
    <div className="modal-backdrop" onClick={onClose}>
      <div className="modal-card" onClick={(e) => e.stopPropagation()}>
        <div className="modal-header">
          <h2>
            <Sparkles size={16} color="#38bdf8" /> AI Sketch-to-CAD Reconstruction
          </h2>
          <button className="cad-btn icon-only" onClick={onClose}><X size={16} /></button>
        </div>

        <div className="modal-body">
          <div className="sketch-layout">
            <div>
              <div className="sketch-preview-box">
                {previewUrl ? (
                  <canvas ref={canvasRef} />
                ) : (
                  <span className="empty-hint">Loading sample sketch…</span>
                )}
              </div>
              {result && (
                <div className="info-note" style={{ marginTop: 10, marginBottom: 0 }}>
                  <strong>{result.detectorName}</strong> · {result.processMs.toFixed(1)}ms<br />
                  {result.note}
                </div>
              )}
              {error && (
                <div className="info-note" style={{ marginTop: 10, borderColor: 'rgba(239,68,68,0.5)', color: '#fca5a5' }}>
                  {error}
                </div>
              )}
            </div>

            <div>
              <input
                ref={fileInputRef}
                type="file"
                accept="image/*"
                style={{ display: 'none' }}
                onChange={(e) => e.target.files?.[0] && handleFile(e.target.files[0])}
              />
              <div style={{ display: 'flex', gap: 6, marginBottom: 14 }}>
                <button className="cad-btn outlined" style={{ flex: 1, justifyContent: 'center' }} onClick={() => fileInputRef.current?.click()}>
                  <Upload size={13} /> Upload Sketch
                </button>
                <button className="cad-btn outlined" onClick={() => { setImageData(''); void runDetection(''); }}>
                  Sample
                </button>
              </div>

              <div className="control-group">
                <label>Detector Pipeline</label>
                <select className="cad-select" style={{ width: '100%' }} value={mode} onChange={(e) => setMode(e.target.value as any)}>
                  <option value="offline_cv">Offline Java CV (Default)</option>
                  <option value="vision_llm">Vision LLM Hook (Optional)</option>
                </select>
              </div>

              <div className="control-group">
                <label><span>Edge Threshold</span><strong>{edgeThreshold}</strong></label>
                <input type="range" min={15} max={120} value={edgeThreshold} onChange={(e) => setEdgeThreshold(Number(e.target.value))} />
              </div>

              <div className="control-group">
                <label><span>Min Line Length (px)</span><strong>{minLineLengthPx}</strong></label>
                <input type="range" min={12} max={80} value={minLineLengthPx} onChange={(e) => setMinLineLengthPx(Number(e.target.value))} />
              </div>

              <label className="check-row">
                <input type="checkbox" checked={orthogonalize} onChange={(e) => setOrthogonalize(e.target.checked)} />
                Orthogonalize walls (snap near 0°/90°)
              </label>

              <label className="check-row">
                <input type="checkbox" checked={snapCorners} onChange={(e) => setSnapCorners(e.target.checked)} />
                Cluster &amp; close corner gaps
              </label>

              <button
                className="cad-btn outlined"
                style={{ width: '100%', justifyContent: 'center', marginTop: 8 }}
                disabled={busy}
                onClick={() => void runDetection()}
              >
                <Wand2 size={13} /> {busy ? 'Analyzing…' : 'Re-run Detection'}
              </button>

              {result && (
                <div style={{ marginTop: 12, fontFamily: 'var(--font-mono)', fontSize: 10.5, color: 'var(--text-muted)', lineHeight: 1.5 }}>
                  Detected primitives: <strong style={{ color: 'var(--accent)' }}>{result.invocations.length} LINE calls</strong><br />
                  Cyan = high confidence (≥75%)<br />
                  Amber = medium confidence
                </div>
              )}
            </div>
          </div>
        </div>

        <div className="modal-footer">
          <button className="cad-btn outlined" onClick={onClose}>Cancel</button>
          <button
            className="cad-btn primary"
            disabled={!result || result.invocations.length === 0 || busy}
            onClick={async () => {
              if (!result) return;
              setBusy(true);
              try {
                await onCommit(result, 'SKETCH');
                onClose();
              } finally {
                setBusy(false);
              }
            }}
          >
            Reconstruct via LINE Tool ({result?.invocations.length ?? 0})
          </button>
        </div>
      </div>
    </div>
  );
};
