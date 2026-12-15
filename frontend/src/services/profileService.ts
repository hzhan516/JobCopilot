import { isAxiosError } from 'axios';
import apiClient from './api';
import type { ApiResponse, Profile, UpdateProfileRequest, UpdateAvatarRequest, PurgeProgress } from '@/types';

export const profileService = {
  getProfile: async (): Promise<Profile> => {
    const response = await apiClient.get<ApiResponse<Profile>>('/v1/profile');
    if (response.data.code === 200) {
      return response.data.data;
    }
    throw new Error(response.data.message);
  },

  updateProfile: async (data: UpdateProfileRequest): Promise<Profile> => {
    const response = await apiClient.put<ApiResponse<Profile>>('/v1/profile', data);
    if (response.data.code === 200) {
      return response.data.data;
    }
    throw new Error(response.data.message);
  },

  updateAvatar: async (data: UpdateAvatarRequest): Promise<Profile> => {
    const response = await apiClient.put<ApiResponse<Profile>>('/v1/profile/avatar', data);
    if (response.data.code === 200) {
      return response.data.data;
    }
    throw new Error(response.data.message);
  },

  /** False until an operator has enabled permanent deletion. */
  deletionAvailable: async (): Promise<boolean> => {
    const response = await apiClient.get<ApiResponse<boolean>>('/v1/profile/account/deletion-availability');
    return response.data.code === 200 && response.data.data === true;
  },

  /**
   * Asks for the permanent deletion of the signed-in account; the typed email is the user's confirmation. The
   * progress cookie is obtained first, so a lost answer does not lose the way to follow the deletion.
   */
  deleteAccount: async (email: string): Promise<void> => {
    await apiClient.post('/v1/profile/account/progress-ticket');
    const response = await apiClient.delete<ApiResponse<null>>('/v1/profile/account', { data: { email } });
    if (response.data.code !== 200) {
      throw new Error(response.data.message);
    }
  },

  /** The deletion this browser holds the secret of, or null when there is none. */
  deletionProgress: async (): Promise<PurgeProgress | null> => {
    try {
      const response = await apiClient.get<ApiResponse<PurgeProgress>>('/v1/profile/account/progress');
      return response.data.data;
    } catch (error) {
      if (isAxiosError(error) && error.response?.status === 404) return null;
      throw error;
    }
  },
};

export default profileService;
