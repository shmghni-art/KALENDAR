import React, { useMemo, useRef, useState } from 'react';
import {
  ChevronLeft,
  ChevronRight,
  Clock,
  MapPin,
  Plus,
  Search,
  Trash2,
  X,
} from 'lucide-react';
import type { PublicCalendarEvent } from '../types';

const MALAY_MONTHS = [
  'Januari',
  'Februari',
  'Mac',
  'April',
  'Mei',
  'Jun',
  'Julai',
  'Ogos',
  'September',
  'Oktober',
  'November',
  'Disember',
];

const MALAY_DAYS_SHORT = ['Isn', 'Sel', 'Rab', 'Kha', 'Jum', 'Sab', 'Ahd'];

interface PublicCalendarViewProps {
  events: PublicCalendarEvent[];
  onAddEvent: (event: Omit<PublicCalendarEvent, 'id'>) => void;
  onDeleteEvent: (id: string) => void;
  onSecretTrigger: () => void;
}

function toIsoDate(year: number, monthIndex: number, day: number): string {
  const m = String(monthIndex + 1).padStart(2, '0');
  const d = String(day).padStart(2, '0');
  return `${year}-${m}-${d}`;
}

function formatMalayDate(iso: string): string {
  const [y, m, d] = iso.split('-').map(Number);
  if (!y || !m || !d) return iso;
  return `${d} ${MALAY_MONTHS[m - 1]} ${y}`;
}

export const PublicCalendarView: React.FC<PublicCalendarViewProps> = ({
  events,
  onAddEvent,
  onDeleteEvent,
  onSecretTrigger,
}) => {
  const today = useMemo(() => new Date(), []);
  const todayIso = useMemo(
    () => toIsoDate(today.getFullYear(), today.getMonth(), today.getDate()),
    [today]
  );

  const [viewYear, setViewYear] = useState(today.getFullYear());
  const [viewMonth, setViewMonth] = useState(today.getMonth());
  const [selectedIso, setSelectedIso] = useState(todayIso);
  const [searchQuery, setSearchQuery] = useState('');
  const [showAddModal, setShowAddModal] = useState(false);

  // Add event form state
  const [title, setTitle] = useState('');
  const [time, setTime] = useState('09:00');
  const [location, setLocation] = useState('');
  const [notes, setNotes] = useState('');

  // Silent secret tap sequence tracker (5 consecutive taps on any date containing 5: 5, 15, or 25)
  const tapStateRef = useRef<{ count: number; lastMs: number }>({ count: 0, lastMs: 0 });

  const handleDaySelect = (dayNumber: number, iso: string) => {
    setSelectedIso(iso);

    const now = Date.now();
    const containsFive = String(dayNumber).includes('5');
    if (!containsFive) {
      tapStateRef.current = { count: 0, lastMs: 0 };
      return;
    }

    if (tapStateRef.current.count > 0 && now - tapStateRef.current.lastMs > 4000) {
      tapStateRef.current = { count: 0, lastMs: 0 };
    }

    const nextCount = tapStateRef.current.count + 1;
    tapStateRef.current = { count: nextCount, lastMs: now };

    if (nextCount >= 5) {
      tapStateRef.current = { count: 0, lastMs: 0 };
      onSecretTrigger();
    }
  };

  const goPrevMonth = () => {
    if (viewMonth === 0) {
      setViewMonth(11);
      setViewYear((y) => y - 1);
    } else {
      setViewMonth((m) => m - 1);
    }
  };

  const goNextMonth = () => {
    if (viewMonth === 11) {
      setViewMonth(0);
      setViewYear((y) => y + 1);
    } else {
      setViewMonth((m) => m + 1);
    }
  };

  const goToday = () => {
    setViewYear(today.getFullYear());
    setViewMonth(today.getMonth());
    setSelectedIso(todayIso);
  };

  const calendarCells = useMemo(() => {
    const firstOfMonth = new Date(viewYear, viewMonth, 1);
    // Monday = 0 .. Sunday = 6
    const leadingBlanks = (firstOfMonth.getDay() + 6) % 7;
    const daysInMonth = new Date(viewYear, viewMonth + 1, 0).getDate();
    const totalCells = Math.ceil((leadingBlanks + daysInMonth) / 7) * 7;

    return Array.from({ length: totalCells }, (_, idx) => {
      const dayNumber = idx - leadingBlanks + 1;
      if (dayNumber < 1 || dayNumber > daysInMonth) {
        return null;
      }
      return {
        dayNumber,
        iso: toIsoDate(viewYear, viewMonth, dayNumber),
      };
    });
  }, [viewYear, viewMonth]);

  const eventsByDate = useMemo(() => {
    const map = new Map<string, PublicCalendarEvent[]>();
    for (const evt of events) {
      const list = map.get(evt.dateIso) ?? [];
      list.push(evt);
      map.set(evt.dateIso, list);
    }
    return map;
  }, [events]);

  const selectedDayEvents = useMemo(() => {
    return (eventsByDate.get(selectedIso) ?? []).slice().sort((a, b) => a.time.localeCompare(b.time));
  }, [eventsByDate, selectedIso]);

  const searchResults = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    if (!q) return [];
    return events
      .filter(
        (e) =>
          e.title.toLowerCase().includes(q) ||
          (e.location ?? '').toLowerCase().includes(q) ||
          (e.notes ?? '').toLowerCase().includes(q)
      )
      .sort((a, b) => a.dateIso.localeCompare(b.dateIso));
  }, [events, searchQuery]);

  const monthEventCount = useMemo(() => {
    const prefix = `${viewYear}-${String(viewMonth + 1).padStart(2, '0')}-`;
    return events.filter((e) => e.dateIso.startsWith(prefix)).length;
  }, [events, viewYear, viewMonth]);

  const handleSaveEvent = (e: React.FormEvent) => {
    e.preventDefault();
    if (!title.trim()) return;
    onAddEvent({
      dateIso: selectedIso,
      title: title.trim(),
      time: time.trim() || '09:00',
      location: location.trim() || undefined,
      notes: notes.trim() || undefined,
    });
    setTitle('');
    setTime('09:00');
    setLocation('');
    setNotes('');
    setShowAddModal(false);
  };

  return (
    <div className="min-h-screen bg-[#F8F9FA] text-[#111827] flex flex-col">
      {/* Clean 3-Zone Top Bar */}
      <header className="sticky top-0 z-30 bg-white/95 backdrop-blur-sm border-b border-gray-200">
        <div className="max-w-7xl mx-auto px-4 sm:px-6 lg:px-8 h-16 flex items-center justify-between gap-6">
          <span className="font-display text-lg font-bold tracking-tight text-[#111827] whitespace-nowrap shrink-0">
            KALENDAR P
          </span>

          <div className="hidden md:flex items-center gap-6 text-sm text-[#4B5563]">
            <button
              type="button"
              onClick={goToday}
              className="hover:text-[#111827] transition-colors whitespace-nowrap shrink-0 cursor-pointer"
            >
              Hari Ini
            </button>
            <span className="text-gray-300" aria-hidden="true">
              /
            </span>
            <span className="tabular-nums whitespace-nowrap shrink-0">
              {MALAY_MONTHS[viewMonth]} {viewYear}
            </span>
            <span className="text-gray-300" aria-hidden="true">
              ·
            </span>
            <span className="tabular-nums whitespace-nowrap shrink-0">
              {monthEventCount} acara bulan ini
            </span>
          </div>

          <button
            type="button"
            onClick={() => setShowAddModal(true)}
            className="inline-flex items-center gap-2 px-4 py-2 min-h-[40px] rounded-lg bg-[#1E3A5F] text-white text-sm font-medium hover:bg-[#162C49] transition-colors whitespace-nowrap shrink-0 cursor-pointer"
          >
            <Plus className="w-4 h-4" />
            <span>Tambah Acara</span>
          </button>
        </div>
      </header>

      {/* Main Responsive Workspace */}
      <main className="flex-1 max-w-7xl w-full mx-auto px-4 sm:px-6 lg:px-8 py-6 lg:py-8">
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 lg:gap-8 items-start">
          {/* Calendar Grid Column */}
          <section className="lg:col-span-8 bg-white border border-gray-200 rounded-2xl p-4 sm:p-6">
            <div className="flex items-center justify-between gap-4 pb-5 border-b border-gray-100">
              <div>
                <h1 className="text-xl sm:text-2xl font-bold tracking-tight text-[#111827] tabular-nums">
                  {MALAY_MONTHS[viewMonth]} {viewYear}
                </h1>
                <p className="text-xs sm:text-sm text-[#6B7280] mt-0.5 tabular-nums">
                  Hari ini: {formatMalayDate(todayIso)}
                </p>
              </div>

              <div className="flex items-center gap-2">
                <button
                  type="button"
                  onClick={goToday}
                  className="md:hidden px-3 py-2 min-h-[40px] text-xs font-medium text-[#1E3A5F] bg-gray-100 rounded-lg hover:bg-gray-200 transition-colors whitespace-nowrap cursor-pointer"
                >
                  Hari Ini
                </button>
                <button
                  type="button"
                  onClick={goPrevMonth}
                  aria-label="Bulan sebelum"
                  className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-lg border border-gray-200 text-gray-700 hover:bg-gray-50 transition-colors cursor-pointer"
                >
                  <ChevronLeft className="w-5 h-5" />
                </button>
                <button
                  type="button"
                  onClick={goNextMonth}
                  aria-label="Bulan seterusnya"
                  className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-lg border border-gray-200 text-gray-700 hover:bg-gray-50 transition-colors cursor-pointer"
                >
                  <ChevronRight className="w-5 h-5" />
                </button>
              </div>
            </div>

            {/* Weekday Header */}
            <div className="grid grid-cols-7 gap-1 pt-4 pb-2">
              {MALAY_DAYS_SHORT.map((day) => (
                <div
                  key={day}
                  className="text-center text-xs font-medium text-[#6B7280] py-1"
                >
                  {day}
                </div>
              ))}
            </div>

            {/* Days Grid */}
            <div className="grid grid-cols-7 gap-1 sm:gap-2">
              {calendarCells.map((cell, idx) => {
                if (!cell) {
                  return <div key={`blank-${idx}`} className="aspect-square sm:min-h-[84px]" />;
                }

                const dayEvents = eventsByDate.get(cell.iso) ?? [];
                const isSelected = cell.iso === selectedIso;
                const isToday = cell.iso === todayIso;

                return (
                  <button
                    key={cell.iso}
                    type="button"
                    onClick={() => handleDaySelect(cell.dayNumber, cell.iso)}
                    className={`group relative flex flex-col items-start justify-between p-2 sm:p-2.5 min-h-[52px] sm:min-h-[84px] rounded-xl border text-left transition-colors cursor-pointer select-none focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1E3A5F] ${
                      isSelected
                        ? 'bg-[#1E3A5F] border-[#1E3A5F] text-white'
                        : isToday
                          ? 'bg-[#EFF3F8] border-[#CBD5E1] text-[#111827] hover:bg-[#E5ECF4]'
                          : 'bg-white border-transparent hover:border-gray-200 hover:bg-gray-50 text-[#111827]'
                    }`}
                  >
                    <span
                      className={`text-sm sm:text-base tabular-nums ${
                        isSelected || isToday ? 'font-bold' : 'font-medium'
                      }`}
                    >
                      {cell.dayNumber}
                    </span>

                    {dayEvents.length > 0 && (
                      <div className="w-full mt-1 space-y-0.5 overflow-hidden">
                        <p
                          className={`hidden sm:block text-[11px] leading-tight truncate ${
                            isSelected ? 'text-white/90' : 'text-[#1E3A5F] font-medium'
                          }`}
                        >
                          {dayEvents[0].title}
                        </p>
                        {dayEvents.length > 1 && (
                          <p
                            className={`hidden sm:block text-[10px] tabular-nums ${
                              isSelected ? 'text-white/75' : 'text-[#6B7280]'
                            }`}
                          >
                            +{dayEvents.length - 1} lagi
                          </p>
                        )}
                        <div className="flex sm:hidden items-center gap-1 pt-0.5">
                          <span
                            className={`w-1.5 h-1.5 rounded-full ${
                              isSelected ? 'bg-white' : 'bg-[#1E3A5F]'
                            }`}
                          />
                        </div>
                      </div>
                    )}
                  </button>
                );
              })}
            </div>
          </section>

          {/* Agenda & Search Sidebar */}
          <aside className="lg:col-span-4 space-y-6">
            {/* Search Input */}
            <div className="bg-white border border-gray-200 rounded-2xl p-4 sm:p-5">
              <label htmlFor="calendar-search" className="block text-sm font-semibold text-[#111827] mb-2">
                Carian Acara
              </label>
              <div className="relative">
                <Search className="w-4 h-4 text-gray-400 absolute left-3 top-1/2 -translate-y-1/2 pointer-events-none" />
                <input
                  id="calendar-search"
                  type="text"
                  value={searchQuery}
                  onChange={(e) => setSearchQuery(e.target.value)}
                  placeholder="Cari tajuk, lokasi atau nota..."
                  className="w-full pl-9 pr-8 py-2.5 text-sm bg-[#F8F9FA] border border-gray-200 rounded-lg focus:outline-none focus:ring-2 focus:ring-[#1E3A5F]/20 focus:border-[#1E3A5F]"
                />
                {searchQuery && (
                  <button
                    type="button"
                    onClick={() => setSearchQuery('')}
                    aria-label="Kosongkan carian"
                    className="absolute right-2.5 top-1/2 -translate-y-1/2 text-gray-400 hover:text-gray-600 cursor-pointer"
                  >
                    <X className="w-4 h-4" />
                  </button>
                )}
              </div>

              {searchQuery.trim() && (
                <div className="mt-4 pt-3 border-t border-gray-100 space-y-2.5 max-h-56 overflow-y-auto">
                  {searchResults.length === 0 ? (
                    <p className="text-xs text-[#6B7280]">Tiada acara sepadan ditemui.</p>
                  ) : (
                    searchResults.map((evt) => (
                      <button
                        key={evt.id}
                        type="button"
                        onClick={() => {
                          const [y, m] = evt.dateIso.split('-').map(Number);
                          setViewYear(y);
                          setViewMonth(m - 1);
                          setSelectedIso(evt.dateIso);
                        }}
                        className="w-full text-left py-1.5 hover:bg-gray-50 rounded-lg px-2 transition-colors cursor-pointer"
                      >
                        <p className="text-sm font-medium text-[#111827] truncate">{evt.title}</p>
                        <p className="text-xs text-[#6B7280] tabular-nums">
                          {formatMalayDate(evt.dateIso)} · {evt.time}
                        </p>
                      </button>
                    ))
                  )}
                </div>
              )}
            </div>

            {/* Selected Day Agenda */}
            <div className="bg-white border border-gray-200 rounded-2xl p-4 sm:p-5">
              <div className="flex items-center justify-between gap-2 pb-4 border-b border-gray-100">
                <div>
                  <h2 className="text-base font-bold text-[#111827]">Agenda Tarikh</h2>
                  <p className="text-xs text-[#6B7280] mt-0.5 tabular-nums">
                    {formatMalayDate(selectedIso)}
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() => setShowAddModal(true)}
                  className="text-xs font-medium text-[#1E3A5F] hover:underline whitespace-nowrap cursor-pointer"
                >
                  + Acara Baru
                </button>
              </div>

              {selectedDayEvents.length === 0 ? (
                <div className="py-10 text-center">
                  <p className="text-sm text-[#4B5563]">Tiada acara dijadualkan.</p>
                  <p className="text-xs text-[#6B7280] mt-1">
                    Tekan Tambah Acara untuk merekod jadual bagi tarikh ini.
                  </p>
                </div>
              ) : (
                <ul className="divide-y divide-gray-100 mt-1">
                  {selectedDayEvents.map((evt) => (
                    <li key={evt.id} className="py-3.5 flex items-start justify-between gap-3">
                      <div className="min-w-0 space-y-1">
                        <p className="text-sm font-semibold text-[#111827] leading-snug">
                          {evt.title}
                        </p>
                        <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1 text-xs text-[#6B7280] tabular-nums">
                          <span className="inline-flex items-center gap-1">
                            <Clock className="w-3.5 h-3.5" />
                            {evt.time}
                          </span>
                          {evt.location && (
                            <>
                              <span aria-hidden="true">·</span>
                              <span className="inline-flex items-center gap-1">
                                <MapPin className="w-3.5 h-3.5" />
                                {evt.location}
                              </span>
                            </>
                          )}
                        </div>
                        {evt.notes && (
                          <p className="text-xs text-[#4B5563] leading-relaxed">{evt.notes}</p>
                        )}
                      </div>
                      <button
                        type="button"
                        onClick={() => onDeleteEvent(evt.id)}
                        aria-label={`Padam ${evt.title}`}
                        className="p-2 text-gray-400 hover:text-red-600 rounded-lg hover:bg-red-50 transition-colors shrink-0 cursor-pointer"
                      >
                        <Trash2 className="w-4 h-4" />
                      </button>
                    </li>
                  ))}
                </ul>
              )}
            </div>
          </aside>
        </div>
      </main>

      {/* Add Event Modal */}
      {showAddModal && (
        <div
          className="fixed inset-0 z-50 bg-black/40 backdrop-blur-xs flex items-center justify-center p-4"
          role="dialog"
          aria-modal="true"
          aria-labelledby="add-event-title"
        >
          <div className="bg-white rounded-2xl border border-gray-200 w-full max-w-md p-6">
            <div className="flex items-center justify-between pb-4 border-b border-gray-100">
              <div>
                <h2 id="add-event-title" className="text-lg font-bold text-[#111827]">
                  Tambah Acara Kalendar
                </h2>
                <p className="text-xs text-[#6B7280] tabular-nums mt-0.5">
                  {formatMalayDate(selectedIso)}
                </p>
              </div>
              <button
                type="button"
                onClick={() => setShowAddModal(false)}
                aria-label="Tutup"
                className="p-2 text-gray-400 hover:text-gray-700 rounded-lg cursor-pointer"
              >
                <X className="w-5 h-5" />
              </button>
            </div>

            <form onSubmit={handleSaveEvent} className="space-y-4 mt-4">
              <div>
                <label className="block text-xs font-medium text-[#374151] mb-1">
                  Tajuk Acara
                </label>
                <input
                  type="text"
                  required
                  autoFocus
                  value={title}
                  onChange={(e) => setTitle(e.target.value)}
                  placeholder="Contoh: Mesyuarat Projek"
                  className="w-full px-3 py-2.5 text-sm border border-gray-200 rounded-lg focus:outline-none focus:ring-2 focus:ring-[#1E3A5F]/20 focus:border-[#1E3A5F]"
                />
              </div>

              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="block text-xs font-medium text-[#374151] mb-1">Masa</label>
                  <input
                    type="time"
                    value={time}
                    onChange={(e) => setTime(e.target.value)}
                    className="w-full px-3 py-2.5 text-sm border border-gray-200 rounded-lg tabular-nums focus:outline-none focus:ring-2 focus:ring-[#1E3A5F]/20 focus:border-[#1E3A5F]"
                  />
                </div>
                <div>
                  <label className="block text-xs font-medium text-[#374151] mb-1">
                    Lokasi (Pilihan)
                  </label>
                  <input
                    type="text"
                    value={location}
                    onChange={(e) => setLocation(e.target.value)}
                    placeholder="Pejabat / Dalam Talian"
                    className="w-full px-3 py-2.5 text-sm border border-gray-200 rounded-lg focus:outline-none focus:ring-2 focus:ring-[#1E3A5F]/20 focus:border-[#1E3A5F]"
                  />
                </div>
              </div>

              <div>
                <label className="block text-xs font-medium text-[#374151] mb-1">
                  Nota (Pilihan)
                </label>
                <textarea
                  rows={3}
                  value={notes}
                  onChange={(e) => setNotes(e.target.value)}
                  placeholder="Butiran ringkas acara..."
                  className="w-full px-3 py-2.5 text-sm border border-gray-200 rounded-lg focus:outline-none focus:ring-2 focus:ring-[#1E3A5F]/20 focus:border-[#1E3A5F] resize-none"
                />
              </div>

              <div className="flex items-center justify-end gap-2 pt-2">
                <button
                  type="button"
                  onClick={() => setShowAddModal(false)}
                  className="px-4 py-2 text-sm font-medium text-gray-600 hover:text-gray-900 rounded-lg cursor-pointer"
                >
                  Batal
                </button>
                <button
                  type="submit"
                  className="px-5 py-2 text-sm font-medium text-white bg-[#1E3A5F] hover:bg-[#162C49] rounded-lg transition-colors cursor-pointer"
                >
                  Simpan Acara
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );
};
