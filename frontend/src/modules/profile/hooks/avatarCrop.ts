export interface Photo {
  url: string;
  width: number;
  height: number;
}

// x and y place the square inside the photo, from 0 (left, top) to 1 (right, bottom). zoom 1 is the largest square.
export interface Crop {
  x: number;
  y: number;
  zoom: number;
}

export const CENTRED: Crop = { x: 0.5, y: 0.5, zoom: 1 };
export const MAX_ZOOM = 3;
const MAX_OUTPUT = 1024; // enough for the 256 px photo that is saved

const between = (value: number, low: number, high: number) => Math.min(high, Math.max(low, value));

// The square to keep, in pixels of the photo.
export function cropSquare({ width, height }: Photo, { x, y, zoom }: Crop) {
  const side = Math.min(width, height) / zoom;
  return { left: x * (width - side), top: y * (height - side), side };
}

// Moves the photo under the square by a part of the square: 0.1 is one tenth of the preview.
export function moveCrop(photo: Photo, crop: Crop, right: number, down: number): Crop {
  const { left, top, side } = cropSquare(photo, crop);
  const place = (start: number, room: number) => (room > 0 ? between(start / room, 0, 1) : 0.5);
  return {
    ...crop,
    x: place(left - right * side, photo.width - side),
    y: place(top - down * side, photo.height - side),
  };
}

export function zoomCrop(crop: Crop, zoom: number): Crop {
  return { ...crop, zoom: between(zoom, 1, MAX_ZOOM) };
}

// Rejects when the browser cannot read the file as an image. The caller revokes the URL.
export async function openPhoto(file: File): Promise<Photo> {
  const url = URL.createObjectURL(file);
  try {
    const { naturalWidth: width, naturalHeight: height } = await decode(url);
    if (!width || !height) throw new Error('The image has no size');
    return { url, width, height };
  } catch (cause) {
    URL.revokeObjectURL(url);
    throw cause;
  }
}

// The square as a JPEG. Cloudinary makes the final 256 × 256 photo from it.
export async function cropPhoto(photo: Photo, crop: Crop): Promise<Blob> {
  const image = await decode(photo.url);
  const { left, top, side } = cropSquare(photo, crop);
  const size = Math.max(1, Math.round(Math.min(side, MAX_OUTPUT)));
  const canvas = document.createElement('canvas');
  canvas.width = size;
  canvas.height = size;
  const context = canvas.getContext('2d');
  if (!context) throw new Error('This browser cannot crop the photo');
  context.fillStyle = 'white'; // JPEG has no transparency
  context.fillRect(0, 0, size, size);
  context.drawImage(image, left, top, side, side, 0, 0, size, size);
  return new Promise((resolve, reject) => {
    canvas.toBlob(blob => (blob ? resolve(blob) : reject(new Error('The photo was not cropped'))), 'image/jpeg', 0.92);
  });
}

async function decode(url: string) {
  const image = new Image();
  image.src = url;
  await image.decode();
  return image;
}
