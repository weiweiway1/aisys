<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import { ElMessageBox, type InputInstance } from "element-plus";
import { useRoute, useRouter } from "vue-router";
import { getSampleImageBlob } from "@/api/dataset";
import bicyclePhoto from "@/assets/annotation-bicycle.webp";
import Download from "~icons/ri/download-2-line";
import Focus from "~icons/ri/focus-3-line";
import FolderOpen from "~icons/ri/folder-open-line";
import ImageIcon from "~icons/ri/image-line";
import Upload from "~icons/ri/upload-2-line";

defineOptions({ name: "DatasetAnnotation" });

interface Point {
  x: number;
  y: number;
}

interface Rectangle extends Point {
  width: number;
  height: number;
}

interface Annotation extends Rectangle {
  id: number;
  category: string;
}

interface AnnotationImage {
  src: string;
  name: string;
  width: number;
  height: number;
  objectUrl: boolean;
  source?: DatasetImageSource;
}

interface DatasetImageSource {
  datasetId: string;
  versionId: string;
  sampleIndex: number;
}

const route = useRoute();
const router = useRouter();
const picker = ref<HTMLInputElement>();
const categoryInput = ref<InputInstance>();
const image = ref<AnnotationImage>();
const boxes = ref<Annotation[]>([]);
const selectedId = ref<number>();
const drag = ref<{ pointerId: number; start: Point; end: Point }>();
const loading = ref(false);
const imageError = ref("");
let nextId = 1;
let imageRequest = 0;

const selectedBox = computed(() =>
  boxes.value.find(box => box.id === selectedId.value)
);
const canExport = computed(
  () => boxes.value.length > 0 && boxes.value.every(box => box.category.trim())
);
const imageSurfaceWidth = computed(() => {
  if (!image.value) return "";
  const { width, height } = image.value;
  const ratio = width / height;
  return `min(100%, ${width}px, ${ratio * 63}vh, ${ratio * 620}px)`;
});
const draftBox = computed(() =>
  drag.value ? rectangleBetween(drag.value.start, drag.value.end) : undefined
);

function rectangleBetween(start: Point, end: Point): Rectangle {
  return {
    x: Math.min(start.x, end.x),
    y: Math.min(start.y, end.y),
    width: Math.abs(end.x - start.x),
    height: Math.abs(end.y - start.y)
  };
}

function imagePoint(event: PointerEvent, bounds: DOMRect): Point {
  const x = Math.min(
    1,
    Math.max(0, (event.clientX - bounds.left) / bounds.width)
  );
  const y = Math.min(
    1,
    Math.max(0, (event.clientY - bounds.top) / bounds.height)
  );
  return {
    x: Math.round(x * image.value.width),
    y: Math.round(y * image.value.height)
  };
}

function boxStyle(box: Rectangle) {
  const { width, height } = image.value;
  return {
    left: `${(box.x / width) * 100}%`,
    top: `${(box.y / height) * 100}%`,
    width: `${(box.width / width) * 100}%`,
    height: `${(box.height / height) * 100}%`
  };
}

function startDrag(event: PointerEvent) {
  if (!event.isPrimary || event.button !== 0 || !image.value || loading.value) {
    return;
  }

  const surface = event.currentTarget as HTMLElement;
  const point = imagePoint(event, surface.getBoundingClientRect());
  surface.setPointerCapture(event.pointerId);
  drag.value = { pointerId: event.pointerId, start: point, end: point };
}

function moveDrag(event: PointerEvent) {
  if (drag.value?.pointerId !== event.pointerId) return;
  const bounds = (event.currentTarget as HTMLElement).getBoundingClientRect();
  drag.value.end = imagePoint(event, bounds);
}

function finishDrag(event: PointerEvent) {
  if (drag.value?.pointerId !== event.pointerId) return;

  const bounds = (event.currentTarget as HTMLElement).getBoundingClientRect();
  const rectangle = rectangleBetween(
    drag.value.start,
    imagePoint(event, bounds)
  );
  drag.value = undefined;
  const screenWidth = (rectangle.width / image.value.width) * bounds.width;
  const screenHeight = (rectangle.height / image.value.height) * bounds.height;
  if (screenWidth < 4 || screenHeight < 4) return;

  const box = { ...rectangle, id: nextId++, category: "" };
  boxes.value.push(box);
  selectedId.value = box.id;
  nextTick(() => categoryInput.value?.focus());
}

function cancelDrag(event: PointerEvent) {
  if (drag.value?.pointerId === event.pointerId) drag.value = undefined;
}

async function loadImage(
  src: string,
  name: string,
  objectUrl = false,
  source?: DatasetImageSource
) {
  const request = ++imageRequest;
  loading.value = true;
  imageError.value = "";
  try {
    const preview = new Image();
    preview.src = src;
    await preview.decode();

    if (request !== imageRequest) {
      if (objectUrl) URL.revokeObjectURL(src);
      return false;
    }

    if (image.value?.objectUrl) URL.revokeObjectURL(image.value.src);
    image.value = {
      src,
      name,
      width: preview.naturalWidth,
      height: preview.naturalHeight,
      objectUrl,
      source
    };
    boxes.value = [];
    selectedId.value = undefined;
    drag.value = undefined;
    nextId = 1;
    return true;
  } catch {
    if (objectUrl) URL.revokeObjectURL(src);
    if (request === imageRequest)
      imageError.value = "无法打开这张图片，请选择可读取的图像文件。";
    return false;
  } finally {
    if (request === imageRequest) loading.value = false;
  }
}

async function confirmImageReplacement() {
  if (!boxes.value.length) return true;
  try {
    await ElMessageBox.confirm(
      "更换图片会清空当前标注。如需保留，请先导出。",
      "更换图片",
      { confirmButtonText: "更换图片", cancelButtonText: "继续标注" }
    );
    return true;
  } catch {
    return false;
  }
}

async function chooseImage(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = "";
  if (!file || !(await confirmImageReplacement())) return;

  const opened = await loadImage(URL.createObjectURL(file), file.name, true);
  if (opened && route.query.datasetId != null) {
    await router.replace({ name: "DatasetAnnotation" });
  }
}

async function chooseDataset() {
  if (await confirmImageReplacement()) {
    await router.push({ path: "/dataset/list", query: { mode: "annotation" } });
  }
}

function removeBox(id: number) {
  boxes.value = boxes.value.filter(box => box.id !== id);
  if (selectedId.value === id) selectedId.value = boxes.value.at(-1)?.id;
}

function exportAnnotations() {
  if (!image.value || !canExport.value) return;

  const names = [...new Set(boxes.value.map(box => box.category.trim()))];
  const categories = names.map((name, index) => ({ id: index + 1, name }));
  const categoryIds = new Map(categories.map(({ id, name }) => [name, id]));
  const { name, width, height, source } = image.value;
  const data = {
    info: { description: "目标识别框选标注", source },
    images: [{ id: 1, file_name: name, width, height }],
    categories,
    annotations: boxes.value.map(box => ({
      id: box.id,
      image_id: 1,
      category_id: categoryIds.get(box.category.trim()),
      bbox: [box.x, box.y, box.width, box.height],
      area: box.width * box.height,
      iscrowd: 0
    }))
  };

  const url = URL.createObjectURL(
    new Blob([JSON.stringify(data, null, 2)], { type: "application/json" })
  );
  const link = document.createElement("a");
  link.href = url;
  link.download = `${name.replace(/\.[^.]+$/, "")}-annotations.json`;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

watch(
  () =>
    [
      route.name,
      route.query.datasetId,
      route.query.versionId,
      route.query.sampleIndex,
      route.query.fileName
    ] as const,
  async (
    [name, datasetId, versionId, sample, fileName],
    _previous,
    onCleanup
  ) => {
    if (name !== "DatasetAnnotation") return;

    const request = new AbortController();
    onCleanup(() => {
      request.abort();
      imageRequest++;
    });

    if ([datasetId, versionId, sample].every(value => value == null)) {
      if (!image.value) await loadImage(bicyclePhoto, "公园自行车示例.webp");
      return;
    }

    const sampleIndex = Number(sample);
    if (
      typeof datasetId !== "string" ||
      !/^\d+$/.test(datasetId) ||
      typeof versionId !== "string" ||
      !/^\d+$/.test(versionId) ||
      typeof sample !== "string" ||
      !/^\d+$/.test(sample) ||
      !Number.isSafeInteger(sampleIndex)
    ) {
      loading.value = false;
      imageError.value = "样本地址不完整，请从数据集预览中重新选择。";
      return;
    }

    loading.value = true;
    imageError.value = "";
    const src = await getSampleImageBlob(
      datasetId,
      versionId,
      sampleIndex,
      request.signal
    );
    if (request.signal.aborted) {
      if (src) URL.revokeObjectURL(src);
      return;
    }
    if (!src) {
      imageError.value =
        "无法读取数据集图片，请确认版本就绪且当前账号拥有访问权限。";
      loading.value = false;
      return;
    }

    await loadImage(
      src,
      typeof fileName === "string" && fileName
        ? fileName
        : `样本 ${sampleIndex + 1}`,
      true,
      {
        datasetId,
        versionId,
        sampleIndex
      }
    );
  },
  { immediate: true }
);

onBeforeUnmount(() => {
  imageRequest++;
  if (image.value?.objectUrl) URL.revokeObjectURL(image.value.src);
});
</script>

<template>
  <main class="annotation-page">
    <header class="annotation-heading">
      <div class="annotation-heading__body">
        <div class="annotation-heading__icon"><Focus aria-hidden="true" /></div>
        <div>
          <h1>数据集标注</h1>
          <p>在图像上拖出矩形框，为每个目标填写类别。</p>
        </div>
      </div>
      <div class="annotation-heading__actions">
        <input
          ref="picker"
          hidden
          type="file"
          accept="image/*"
          @change="chooseImage"
        />
        <el-button :icon="Upload" :disabled="loading" @click="picker?.click()">
          选择本地图片
        </el-button>
        <el-button
          :icon="FolderOpen"
          :disabled="loading"
          @click="chooseDataset"
        >
          从已上传数据集选图
        </el-button>
        <el-button
          :icon="Download"
          type="primary"
          :disabled="!canExport || loading"
          @click="exportAnnotations"
        >
          导出 COCO JSON
        </el-button>
      </div>
    </header>

    <el-alert
      v-if="imageError"
      :title="imageError"
      type="error"
      :closable="false"
      show-icon
    />

    <div class="annotation-layout">
      <section
        class="annotation-panel canvas-panel"
        aria-labelledby="image-canvas"
      >
        <header class="annotation-panel__header">
          <div>
            <h2 id="image-canvas">图像画布</h2>
            <p v-if="image" class="image-name" :title="image.name">
              {{ image.name }}
            </p>
          </div>
          <span v-if="image" class="image-size"
            >{{ image.width }} × {{ image.height }} px</span
          >
        </header>
        <div v-loading="loading" class="canvas-viewport">
          <div
            v-if="image"
            class="image-surface"
            :style="{ width: imageSurfaceWidth }"
          >
            <img :src="image.src" :alt="image.name" draggable="false" />
            <div
              class="annotation-surface"
              aria-label="拖拽绘制矩形标注框"
              @pointerdown="startDrag"
              @pointermove="moveDrag"
              @pointerup="finishDrag"
              @pointercancel="cancelDrag"
              @lostpointercapture="cancelDrag"
            >
              <div
                v-for="box in boxes"
                :key="box.id"
                class="bounding-box"
                :class="{ 'bounding-box--selected': box.id === selectedId }"
                :style="boxStyle(box)"
              >
                <span>{{ box.category.trim() || "待填写类别" }}</span>
              </div>
              <div
                v-if="draftBox"
                class="bounding-box bounding-box--draft"
                :style="boxStyle(draftBox)"
              />
            </div>
          </div>
          <div v-else-if="!loading" class="canvas-empty">
            <ImageIcon aria-hidden="true" />
            <span>选择图片开始标注</span>
          </div>
        </div>
        <p class="canvas-caption">
          图片和标注在当前页面处理，导出后可保留标注结果。
          <a
            v-if="image && !image.objectUrl"
            href="https://commons.wikimedia.org/wiki/File:Bicycle_at_a_mountain_bike_park.jpg"
            target="_blank"
            rel="noopener noreferrer"
            class="canvas-caption__source"
            >示例照片来源</a
          >
          <span v-else-if="image?.source" class="canvas-caption__source">
            数据集样本 {{ image.source.sampleIndex + 1 }}
          </span>
        </p>
      </section>

      <section
        class="annotation-panel labels-panel"
        aria-labelledby="annotation-list"
      >
        <header class="annotation-panel__header">
          <h2 id="annotation-list">标注列表</h2>
          <span class="annotation-count">{{ boxes.length }} 个目标</span>
        </header>

        <div v-if="!boxes.length" class="labels-empty">
          <Focus aria-hidden="true" />
          <p>拖框添加目标标注</p>
        </div>
        <template v-else>
          <ul class="annotation-list">
            <li v-for="box in boxes" :key="box.id">
              <button
                class="annotation-row"
                :class="{ 'annotation-row--selected': box.id === selectedId }"
                type="button"
                :aria-pressed="box.id === selectedId"
                @click="selectedId = box.id"
              >
                <span class="annotation-row__label">{{
                  box.category.trim() || "待填写类别"
                }}</span>
                <span class="annotation-row__size"
                  >{{ box.width }} × {{ box.height }}</span
                >
              </button>
            </li>
          </ul>
          <div v-if="selectedBox" class="annotation-editor">
            <label for="annotation-category">目标类别</label>
            <el-input
              id="annotation-category"
              ref="categoryInput"
              v-model="selectedBox.category"
              maxlength="50"
              placeholder="例如 发动机"
            />
            <p class="annotation-editor__position">
              左上角 ({{ selectedBox.x }}, {{ selectedBox.y }}) px
            </p>
            <el-button type="danger" link @click="removeBox(selectedBox.id)">
              删除选中标注
            </el-button>
          </div>
          <p v-if="!canExport" class="annotation-export-hint">
            填写所有类别后即可导出。
          </p>
        </template>
      </section>
    </div>
  </main>
</template>

<style scoped lang="scss">
.annotation-page {
  --panel-border: var(--el-border-color-lighter);

  display: grid;
  gap: 16px;
  max-width: 1500px;
  margin: 0 auto;
  padding: 16px clamp(12px, 2vw, 24px) 24px;
  color: var(--el-text-color-primary);
}

.annotation-heading,
.annotation-heading__body,
.annotation-heading__actions,
.annotation-panel__header {
  display: flex;
  align-items: center;
  gap: 12px;
}

.annotation-heading {
  flex-wrap: wrap;
  justify-content: space-between;
  padding: 20px;
  background: linear-gradient(
    125deg,
    var(--el-color-primary-light-9),
    var(--el-bg-color) 63%
  );
  border: 1px solid var(--panel-border);
  border-radius: 14px;

  h1 {
    margin: 0;
    font-size: 24px;
    font-weight: 700;
  }

  p {
    margin: 4px 0 0;
    color: var(--el-text-color-regular);
    font-size: 13px;
  }

  &__icon {
    display: grid;
    flex: 0 0 48px;
    width: 48px;
    height: 48px;
    color: var(--el-color-primary);
    font-size: 25px;
    background: var(--el-bg-color);
    border: 1px solid var(--panel-border);
    border-radius: 12px;
    place-items: center;
  }

  &__actions {
    flex-wrap: wrap;
  }

  &__actions :deep(.el-button + .el-button) {
    margin-left: 0;
  }
}

.annotation-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(244px, 280px);
  align-items: start;
  gap: 14px;
}

.annotation-panel {
  min-width: 0;
  overflow: hidden;
  background: var(--el-bg-color);
  border: 1px solid var(--panel-border);
  border-radius: 13px;

  &__header {
    justify-content: space-between;
    min-height: 64px;
    padding: 13px 16px;

    > div {
      min-width: 0;
    }

    h2 {
      margin: 0;
      font-size: 16px;
      font-weight: 650;
    }

    p {
      margin: 3px 0 0;
      color: var(--el-text-color-secondary);
      font-size: 12px;
    }
  }
}

.image-name,
.annotation-row__label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.image-size,
.annotation-count {
  flex: none;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.canvas-caption__source {
  margin-inline-start: 8px;
}

a.canvas-caption__source:hover {
  text-decoration: underline;
}

.canvas-viewport {
  display: grid;
  min-height: clamp(260px, 55vh, 560px);
  padding: 12px;
  background-color: #111d2b;
  background-image: radial-gradient(#29394d 1px, transparent 1px);
  background-size: 16px 16px;
  place-items: center;
}

.image-surface {
  position: relative;
  overflow: hidden;
  line-height: 0;
  border-radius: 4px;
  box-shadow: 0 10px 32px rgb(0 0 0 / 32%);

  img {
    width: 100%;
    display: block;
    user-select: none;
  }
}

.annotation-surface {
  position: absolute;
  inset: 0;
  cursor: crosshair;
  touch-action: none;
}

.bounding-box {
  position: absolute;
  min-width: 1px;
  min-height: 1px;
  color: #82edec;
  background: rgb(82 234 233 / 10%);
  border: 2px solid currentcolor;
  pointer-events: none;

  span {
    display: inline-block;
    max-width: 180px;
    padding: 3px 5px;
    overflow: hidden;
    color: #10252c;
    font-size: 11px;
    font-weight: 650;
    line-height: 1.15;
    text-overflow: ellipsis;
    white-space: nowrap;
    background: #82edec;
  }

  &--selected {
    z-index: 1;
    color: #ffdd83;

    span {
      background: #ffdd83;
    }
  }

  &--draft {
    z-index: 2;
    color: #ffdd83;
    border-style: dashed;
  }
}

.canvas-empty,
.labels-empty {
  display: grid;
  justify-items: center;
  gap: 8px;
  color: var(--el-text-color-secondary);
  font-size: 13px;

  svg {
    font-size: 27px;
  }
}

.canvas-empty {
  color: #b0c4da;
}

.labels-empty {
  margin: 0 16px 16px;
  padding: 24px 8px;
  background: var(--el-fill-color-light);
  border: 1px dashed var(--panel-border);
  border-radius: 9px;

  p {
    margin: 0;
  }
}

.annotation-count {
  padding: 4px 8px;
  background: var(--el-fill-color-light);
  border-radius: 6px;
}

.canvas-caption,
.annotation-export-hint {
  margin: 0;
  padding: 9px 16px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.annotation-list {
  display: grid;
  gap: 5px;
  max-height: 240px;
  margin: 0;
  padding: 0 12px 10px;
  overflow: auto;
  list-style: none;
}

.annotation-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 9px;
  width: 100%;
  padding: 9px 10px;
  background: var(--el-fill-color-light);
  border: 1px solid transparent;
  border-radius: 6px;
  cursor: pointer;

  &--selected {
    background: var(--el-color-primary-light-9);
    border-color: var(--el-color-primary-light-5);
  }

  &__label {
    font-size: 13px;
    font-weight: 500;
  }

  &__size {
    flex: none;
    color: var(--el-text-color-secondary);
    font-size: 12px;
  }
}

.annotation-editor {
  padding: 12px 16px;
  border-top: 1px solid var(--panel-border);

  label {
    display: block;
    margin-bottom: 6px;
    font-size: 13px;
    font-weight: 600;
  }

  &__position {
    margin: 8px 0;
    color: var(--el-text-color-secondary);
    font-size: 12px;
  }
}

.annotation-export-hint {
  padding-top: 0;
}

@media (width <= 970px) {
  .annotation-layout {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
