import { useEffect, useRef, useState } from 'react';
import { profileService } from '../services/profileService';
import { CENTRED, cropPhoto, openPhoto, type Crop, type Photo } from './avatarCrop';
import { AVATAR_ERROR, checkAvatarFile } from './profileValidation';

// Choose a photo, crop it, then save it. Nothing leaves the browser before "Save photo".
export function useAvatar(onSaved: () => void) {
  const [fileName, setFileName] = useState('');
  const [photo, setPhoto] = useState<Photo | null>(null);
  const [crop, setCrop] = useState<Crop>(CENTRED);
  const [rejected, setRejected] = useState('');
  const [problem, setProblem] = useState('');
  const [progress, setProgress] = useState<number | null>(null); // a percentage while the photo is uploading
  const latest = useRef<File | null>(null);

  useEffect(() => () => {
    if (photo) URL.revokeObjectURL(photo.url);
  }, [photo]);
  useEffect(() => () => { latest.current = null; }, []);

  async function choose(file: File) {
    latest.current = file;
    setFileName(file.name);
    setPhoto(null);
    setCrop(CENTRED);
    setProblem('');
    const error = checkAvatarFile(file);
    setRejected(error ?? '');
    if (error) return;
    try {
      const opened = await openPhoto(file);
      if (latest.current === file) setPhoto(opened);
      else URL.revokeObjectURL(opened.url); // another file was chosen meanwhile
    } catch {
      if (latest.current === file) setRejected(AVATAR_ERROR);
    }
  }

  async function save() {
    if (progress !== null) return;
    if (!photo) {
      setProblem('Choose an image first.');
      return;
    }
    setProblem('');
    setProgress(0);
    try {
      const square = await cropPhoto(photo, crop);
      const signed = await profileService.getAvatarSignature();
      await profileService.saveAvatar(await profileService.uploadToCloudinary(signed, square, setProgress));
      onSaved();
    } catch {
      setProblem('We couldn’t save your photo. Try again.'); // the old photo stays
      setProgress(null);
    }
  }

  return { fileName, photo, crop, setCrop, rejected, problem, progress, choose, save };
}
