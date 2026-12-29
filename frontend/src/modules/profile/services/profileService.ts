import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';

/** HTTP-07 GET and PATCH body (CP-PROFILE-S01). Email and sign-in method are read-only. */
export interface CustomerProfile {
  customerId: string;
  email: string;
  phone: string;
  countryOfResidence: string;
  birthday: string;
  displayName: string | null;
  passportNumber: string | null;
  avatarUrl: string | null;
  signInMethod: 'LOCAL' | 'GOOGLE';
}

/** HTTP-07 PATCH. Leave displayName or passportNumber out to keep the saved one. An empty name removes it. */
export interface ProfileUpdate {
  phone: string;
  countryOfResidence: string;
  birthday: string;
  displayName?: string;
  passportNumber?: string;
}

/** Signed parameters Identity issues for one direct upload to Cloudinary (CP-PROFILE-M01). */
export interface AvatarUploadSignature {
  uploadUrl: string;
  apiKey: string;
  timestamp: number;
  signature: string;
  publicId: string;
  transformation: string;
  allowedFormats: string;
  overwrite: boolean;
  invalidate: boolean;
  maxBytes: number;
}


/** The fields of Cloudinary's upload response that Identity checks and stores. */
export interface UploadedAvatar {
  publicId: string;
  version: number;
  format: string;
  signature: string;
}

const CLOUDINARY_UPLOAD = 'https://api.cloudinary.com/';

/*
 * The browser sends the file straight to Cloudinary, so it never passes through the Gateway.
 * This is the one call that does not use the shared HTTP helper: that helper only reaches our own API,
 * and only XMLHttpRequest reports upload progress.
 */
function uploadToCloudinary(signed: AvatarUploadSignature, file: Blob, onProgress: (percent: number) => void) {
  return new Promise<UploadedAvatar>((resolve, reject) => {
    if (!signed.uploadUrl.startsWith(CLOUDINARY_UPLOAD)) {
      reject(new Error('Unexpected upload target'));
      return;
    }
    const form = new FormData();
    form.append('file', file, 'avatar.jpg');
    form.append('api_key', signed.apiKey);
    form.append('timestamp', String(signed.timestamp));
    form.append('signature', signed.signature);
    form.append('public_id', signed.publicId);
    form.append('transformation', signed.transformation);
    form.append('allowed_formats', signed.allowedFormats);
    form.append('overwrite', String(signed.overwrite));
    form.append('invalidate', String(signed.invalidate));

    const request = new XMLHttpRequest();
    request.open('POST', signed.uploadUrl);
    request.upload.onprogress = (event) => {
      if (event.lengthComputable) onProgress(Math.round((event.loaded / event.total) * 100));
    };
    request.onload = () => {
      if (request.status < 200 || request.status >= 300) {
        reject(new Error('Cloudinary rejected the upload'));
        return;
      }
      const body = JSON.parse(request.responseText) as {
        public_id: string; version: number; format: string; signature: string;
      };
      resolve({ publicId: body.public_id, version: body.version, format: body.format, signature: body.signature });
    };
    request.onerror = () => reject(new Error('Cloudinary could not be reached'));
    request.send(form);
  });
}

export const profileService = {
  get: () => http.get<CustomerProfile>(API.profile.me),
  update: (input: ProfileUpdate) => http.patch<CustomerProfile>(API.profile.me, input),
  getAvatarSignature: () => http.post<AvatarUploadSignature>(API.profile.avatarSignature),
  saveAvatar: (uploaded: UploadedAvatar) => http.put<CustomerProfile>(API.profile.avatar, uploaded),
  uploadToCloudinary,
};