const SIZE = 768;
const LABEL_COLORS = ['#fafafa', '#1e293b', '#f59e0b', '#0ea5e9', '#bbf7d0'];
const LABEL_RGB = LABEL_COLORS.map(color => {
  const value = parseInt(color.slice(1), 16);
  return [(value >> 16) & 255, (value >> 8) & 255, value & 255];
});
const EXACT_LABELS = new Map(LABEL_RGB.map((rgb, label) => [rgb.join(','), label]));
const DISPLAY_COLORS = [[0, 0, 0, 0], [239, 68, 68, 245], [245, 158, 11, 255], [14, 165, 233, 255], [34, 197, 94, 135]];
const imageCanvas = document.querySelector('#image-canvas');
const previewImage = document.querySelector('#preview-image');
const overlayCanvas = document.querySelector('#mask-canvas');
const guideCanvas = document.querySelector('#guide-canvas');
const imageCtx = imageCanvas.getContext('2d');
const previewCtx = previewImage.getContext('2d');
const overlayCtx = overlayCanvas.getContext('2d');
const guideCtx = guideCanvas.getContext('2d');
const labelCanvas = document.createElement('canvas');
labelCanvas.width = labelCanvas.height = SIZE;
const labelCtx = labelCanvas.getContext('2d', { willReadFrequently: true });
const sampleSelect = document.querySelector('#sample-select');
const statusEl = document.querySelector('#status');
let samples = [], index = 0, selectedClass = 1, mode = 'brush';
let drawing = false, dirty = false, lastPoint = null, polygon = [], undoStack = [], renderPending = false;

initialize().catch(error => setStatus(error.message, 'error'));

async function initialize() {
  const response = await fetch('/api/annotation/samples');
  if (!response.ok) throw new Error('请运行 run-annotator.ps1，再打开此页面。');
  samples = await response.json();
  if (!samples.length) throw new Error('没有找到本地户型图。');
  updateSamples();
  await loadSample(0);
}

function updateSamples() {
  sampleSelect.replaceChildren();
  samples.forEach((sample, position) => {
    const option = document.createElement('option');
    option.value = String(position);
    option.textContent = `${sample.verified ? '✓ 已审核' : '○ 待审核'}  ${sample.id}`;
    sampleSelect.append(option);
  });
  document.querySelector('#progress').textContent = `已审核 ${samples.filter(sample => sample.verified).length} / ${samples.length}`;
}

async function loadSample(nextIndex) {
  if (dirty && !window.confirm('当前修改还没保存。确定切换图片吗？')) {
    sampleSelect.value = String(index);
    return;
  }
  index = (nextIndex + samples.length) % samples.length;
  sampleSelect.value = String(index);
  dirty = false;
  undoStack = [];
  polygon = [];
  drawGuide();
  setStatus('正在载入自动识别结果…');
  const id = samples[index].id;
  const [image, labels] = await Promise.all([loadImage(`/api/annotation/image/${id}`), loadImage(`/api/annotation/mask/${id}`)]);
  imageCtx.clearRect(0, 0, SIZE, SIZE);
  imageCtx.drawImage(image, 0, 0, SIZE, SIZE);
  previewCtx.clearRect(0, 0, SIZE, SIZE);
  previewCtx.drawImage(image, 0, 0, SIZE, SIZE);
  labelCtx.clearRect(0, 0, SIZE, SIZE);
  labelCtx.drawImage(labels, 0, 0, SIZE, SIZE);
  removeBackground();
  renderOverlay();
  setStatus(samples[index].verified ? '已载入你保存的标签。' : '已载入自动识别结果。检查错误后再确认保存。');
}

function loadImage(path) {
  return new Promise((resolve, reject) => {
    const image = new Image();
    image.onload = () => resolve(image);
    image.onerror = () => reject(new Error('图片加载失败'));
    image.src = `${path}?v=${Date.now()}`;
  });
}

function removeBackground() {
  const pixels = labelCtx.getImageData(0, 0, SIZE, SIZE);
  for (let i = 0; i < pixels.data.length; i += 4) {
    if (pixels.data[i] > 235 && pixels.data[i + 1] > 235 && pixels.data[i + 2] > 235) pixels.data[i + 3] = 0;
  }
  labelCtx.putImageData(pixels, 0, 0);
}

function classOf(r, g, b, a) {
  if (a < 16) return 0;
  const exact = EXACT_LABELS.get(`${r},${g},${b}`);
  if (exact !== undefined) return exact;
  let best = 0, distance = Infinity;
  for (let label = 0; label < LABEL_RGB.length; label++) {
    const rgb = LABEL_RGB[label];
    const dr = r - rgb[0], dg = g - rgb[1], db = b - rgb[2];
    const next = dr * dr + dg * dg + db * db;
    if (next < distance) { best = label; distance = next; }
  }
  return best;
}

function renderOverlay() {
  const source = labelCtx.getImageData(0, 0, SIZE, SIZE).data;
  const output = overlayCtx.createImageData(SIZE, SIZE);
  const shown = document.querySelector('#visible-class').value;
  const counts = [0, 0, 0, 0, 0];
  for (let i = 0; i < source.length; i += 4) {
    const label = classOf(source[i], source[i + 1], source[i + 2], source[i + 3]);
    counts[label]++;
    if (label === 0 || (shown !== 'all' && Number(shown) !== label)) continue;
    const color = DISPLAY_COLORS[label];
    output.data[i] = color[0]; output.data[i + 1] = color[1];
    output.data[i + 2] = color[2]; output.data[i + 3] = color[3];
  }
  overlayCtx.putImageData(output, 0, 0);
  const missing = [1, 2, 3, 4].filter(label => counts[label] === 0).map(label => ['','墙体','门','窗','房间'][label]);
  document.querySelector('#review-hint').textContent = missing.length
    ? `自动结果未标出：${missing.join('、')}。这不代表图中一定没有，请对照原图检查。`
    : '墙体、门、窗、房间均有候选标签，请核对位置。';
}

function scheduleRender() {
  if (renderPending) return;
  renderPending = true;
  requestAnimationFrame(() => { renderPending = false; renderOverlay(); });
}

function point(event) {
  const rect = overlayCanvas.getBoundingClientRect();
  return { x: Math.max(0, Math.min(SIZE - 1, (event.clientX - rect.left) * SIZE / rect.width)),
           y: Math.max(0, Math.min(SIZE - 1, (event.clientY - rect.top) * SIZE / rect.height)) };
}

function checkpoint() {
  undoStack.push(labelCtx.getImageData(0, 0, SIZE, SIZE));
  if (undoStack.length > 12) undoStack.shift();
}

function stroke(from, to) {
  labelCtx.save();
  labelCtx.globalCompositeOperation = selectedClass === 0 ? 'destination-out' : 'source-over';
  labelCtx.strokeStyle = selectedClass === 0 ? '#000' : LABEL_COLORS[selectedClass];
  labelCtx.fillStyle = labelCtx.strokeStyle;
  labelCtx.lineWidth = Number(document.querySelector('#brush-size').value);
  labelCtx.lineCap = labelCtx.lineJoin = 'round';
  labelCtx.beginPath(); labelCtx.moveTo(from.x, from.y); labelCtx.lineTo(to.x, to.y); labelCtx.stroke();
  labelCtx.beginPath(); labelCtx.arc(to.x, to.y, labelCtx.lineWidth / 2, 0, Math.PI * 2); labelCtx.fill();
  labelCtx.restore();
  dirty = true;
  scheduleRender();
}

overlayCanvas.addEventListener('pointerdown', event => {
  if (event.button !== 0) return;
  const p = point(event);
  if (mode === 'polygon') {
    if (!polygon.length) checkpoint();
    polygon.push(p);
    drawGuide();
    setStatus('继续沿边界点击，双击完成圈选；Esc 取消。');
    return;
  }
  checkpoint(); drawing = true; lastPoint = p;
  overlayCanvas.setPointerCapture(event.pointerId);
  stroke(p, p);
});
overlayCanvas.addEventListener('pointermove', event => {
  if (!drawing) return;
  const p = point(event);
  stroke(lastPoint, p);
  lastPoint = p;
});
overlayCanvas.addEventListener('pointerup', () => { drawing = false; lastPoint = null; });
overlayCanvas.addEventListener('pointercancel', () => { drawing = false; lastPoint = null; });
overlayCanvas.addEventListener('dblclick', event => {
  if (mode !== 'polygon') return;
  event.preventDefault();
  if (polygon.length > 1) {
    const a = polygon.at(-1), b = polygon.at(-2);
    if (Math.hypot(a.x - b.x, a.y - b.y) < 8) polygon.pop();
  }
  if (polygon.length < 3) { setStatus('至少点击三个点才能圈选。', 'error'); return; }
  labelCtx.save();
  labelCtx.globalCompositeOperation = selectedClass === 0 ? 'destination-out' : 'source-over';
  labelCtx.fillStyle = selectedClass === 0 ? '#000' : LABEL_COLORS[selectedClass];
  labelCtx.beginPath(); labelCtx.moveTo(polygon[0].x, polygon[0].y);
  polygon.slice(1).forEach(p => labelCtx.lineTo(p.x, p.y));
  labelCtx.closePath(); labelCtx.fill(); labelCtx.restore();
  polygon = []; dirty = true; drawGuide(); scheduleRender();
  setStatus('已圈选填充。检查边界后保存。');
});

function drawGuide() {
  guideCtx.clearRect(0, 0, SIZE, SIZE);
  if (!polygon.length) return;
  guideCtx.strokeStyle = '#d946ef'; guideCtx.fillStyle = '#d946ef'; guideCtx.lineWidth = 3;
  guideCtx.beginPath(); guideCtx.moveTo(polygon[0].x, polygon[0].y);
  polygon.slice(1).forEach(p => guideCtx.lineTo(p.x, p.y));
  guideCtx.stroke();
  polygon.forEach(p => { guideCtx.beginPath(); guideCtx.arc(p.x, p.y, 5, 0, Math.PI * 2); guideCtx.fill(); });
}

document.querySelectorAll('#classes button').forEach(button => button.addEventListener('click', () => {
  selectedClass = Number(button.dataset.class);
  document.querySelectorAll('#classes button').forEach(item => item.classList.toggle('active', item === button));
  const filter = document.querySelector('#visible-class');
  if (filter.value !== 'all' && Number(filter.value) !== selectedClass) filter.value = 'all';
  scheduleRender();
}));

function setMode(next) {
  mode = next; polygon = []; drawGuide();
  document.querySelector('#brush-mode').classList.toggle('active', mode === 'brush');
  document.querySelector('#polygon-mode').classList.toggle('active', mode === 'polygon');
  setStatus(mode === 'polygon' ? '沿房间边界逐点点击，双击填满。' : '按住鼠标左键连续涂抹。');
}
document.querySelector('#brush-mode').addEventListener('click', () => setMode('brush'));
document.querySelector('#polygon-mode').addEventListener('click', () => setMode('polygon'));
document.querySelector('#visible-class').addEventListener('change', scheduleRender);
document.querySelector('#undo').addEventListener('click', undo);
function undo() {
  const previous = undoStack.pop();
  if (!previous) return;
  labelCtx.putImageData(previous, 0, 0);
  polygon = []; drawGuide(); dirty = true; scheduleRender(); setStatus('已撤销。');
}

document.querySelector('#save').addEventListener('click', async () => {
  if (polygon.length) { setStatus('请先双击完成圈选，或按 Esc 取消。', 'error'); return; }
  const button = document.querySelector('#save');
  button.disabled = true; setStatus('正在保存…');
  try {
    const id = samples[index].id;
    const response = await fetch(`/api/annotation/mask/${id}`, {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ image: labelCanvas.toDataURL('image/png') })
    });
    const result = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(result.message || '保存失败');
    samples[index].verified = true; dirty = false;
    updateSamples(); sampleSelect.value = String(index);
    setStatus('已保存审核标签。可切换到下一张。', 'success');
  } catch (error) { setStatus(error.message, 'error'); }
  finally { button.disabled = false; }
});

sampleSelect.addEventListener('change', () => loadSample(Number(sampleSelect.value)).catch(error => setStatus(error.message, 'error')));
document.querySelector('#previous').addEventListener('click', () => loadSample(index - 1).catch(error => setStatus(error.message, 'error')));
document.querySelector('#next').addEventListener('click', () => loadSample(index + 1).catch(error => setStatus(error.message, 'error')));

function bindRange(id, outputId, format, apply = () => {}) {
  const input = document.querySelector(`#${id}`), output = document.querySelector(`#${outputId}`);
  const update = () => { output.value = format(input.value); apply(Number(input.value)); };
  input.addEventListener('input', update); update();
}
bindRange('brush-size', 'brush-output', value => `${value} px`);
bindRange('opacity', 'opacity-output', value => `${value}%`, value => overlayCanvas.style.opacity = value / 100);
function updateZoom(value) {
  const panelWidth = document.querySelector('.image-panel .canvas-scroll').clientWidth - 28;
  const fitWidth = Math.min(SIZE, Math.max(200, panelWidth));
  const size = `${Math.round(fitWidth * value / 100)}px`;
  [document.querySelector('#canvas-stack'), imageCanvas].forEach(element => {
    element.style.width = size;
    element.style.height = size;
  });
}
bindRange('zoom', 'zoom-output', value => `${value}%`, updateZoom);
window.addEventListener('resize', () => updateZoom(Number(document.querySelector('#zoom').value)));

function setStatus(message, type = '') { statusEl.textContent = message; statusEl.className = `status ${type}`; }
document.addEventListener('keydown', event => {
  if (event.ctrlKey && event.key.toLowerCase() === 'z') { event.preventDefault(); undo(); return; }
  if (event.key === 'Escape') { polygon = []; drawGuide(); setStatus('已取消圈选。'); return; }
  if (['INPUT', 'SELECT', 'TEXTAREA'].includes(document.activeElement.tagName)) return;
  if (/^[0-4]$/.test(event.key)) document.querySelector(`#classes button[data-class="${event.key}"]`).click();
  if (event.key === 'ArrowLeft') document.querySelector('#previous').click();
  if (event.key === 'ArrowRight') document.querySelector('#next').click();
});
window.addEventListener('beforeunload', event => { if (dirty) { event.preventDefault(); event.returnValue = ''; } });
