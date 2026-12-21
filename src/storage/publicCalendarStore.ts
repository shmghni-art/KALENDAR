import type { PublicCalendarEvent } from '../types';

const PUBLIC_CALENDAR_STORAGE_KEY = 'kalendar_p_public_events_v1';

function buildDefaultEvents(): PublicCalendarEvent[] {
  const now = new Date();
  const y = now.getFullYear();
  const m = String(now.getMonth() + 1).padStart(2, '0');
  const todayDay = String(now.getDate()).padStart(2, '0');

  return [
    {
      id: 'evt-default-1',
      dateIso: `${y}-${m}-${todayDay}`,
      title: 'Semakan Jadual Mingguan',
      time: '09:30',
      location: 'Bilik Mesyuarat Utama',
      notes: 'Sediakan ringkasan tugasan minggu ini.',
    },
    {
      id: 'evt-default-2',
      dateIso: `${y}-${m}-15`,
      title: 'Temujanji Pemeriksaan Kesihatan',
      time: '14:00',
      location: 'Klinik Kesihatan',
      notes: 'Bawa kad pengenalan dan rekod perubatan.',
    },
  ];
}

/**
 * Strictly isolated storage for the normal public Calendar interface.
 * Never touches IndexedDB Private Space stores or encryption metadata.
 */
export function loadPublicEvents(): PublicCalendarEvent[] {
  try {
    const raw = localStorage.getItem(PUBLIC_CALENDAR_STORAGE_KEY);
    if (!raw) {
      const defaults = buildDefaultEvents();
      localStorage.setItem(PUBLIC_CALENDAR_STORAGE_KEY, JSON.stringify(defaults));
      return defaults;
    }
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

export function savePublicEvents(events: PublicCalendarEvent[]): void {
  localStorage.setItem(PUBLIC_CALENDAR_STORAGE_KEY, JSON.stringify(events));
}
