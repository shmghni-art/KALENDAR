/**
 * @license
 * SPDX-License-Identifier: Apache-2.0
 */

import { useCallback, useEffect, useState } from 'react';
import type { PublicCalendarEvent, VaultSecurityConfig } from './types';
import { loadPublicEvents, savePublicEvents } from './storage/publicCalendarStore';
import { getSecurityConfig } from './storage/privateVaultDb';
import { PublicCalendarView } from './components/PublicCalendarView';
import { AuthGateModal } from './components/AuthGateModal';
import { PrivateSpaceDashboard } from './components/PrivateSpaceDashboard';

type AppEnvironment = 'PUBLIC_CALENDAR' | 'AUTH_GATE' | 'PRIVATE_SPACE';

const INACTIVITY_TIMEOUT_MS = 2 * 60 * 1000; // 2 minutes

export default function App() {
  const [environment, setEnvironment] = useState<AppEnvironment>('PUBLIC_CALENDAR');
  const [publicEvents, setPublicEvents] = useState<PublicCalendarEvent[]>(() => loadPublicEvents());

  // In-memory session state for Private Space (cleared immediately on lock / background / inactivity)
  const [securityConfig, setSecurityConfig] = useState<VaultSecurityConfig | null>(null);
  const [sessionDek, setSessionDek] = useState<CryptoKey | null>(null);

  const lockPrivateSpace = useCallback(() => {
    setSessionDek(null);
    setEnvironment('PUBLIC_CALENDAR');
  }, []);

  // Auto-lock when application tab enters background or page hides
  useEffect(() => {
    const handleVisibilityChange = () => {
      if (
        document.visibilityState === 'hidden' &&
        environment !== 'PUBLIC_CALENDAR' &&
        (securityConfig?.autoLockOnBackground ?? true)
      ) {
        lockPrivateSpace();
      }
    };

    const handlePageHide = () => {
      if (environment !== 'PUBLIC_CALENDAR') {
        lockPrivateSpace();
      }
    };

    document.addEventListener('visibilitychange', handleVisibilityChange);
    window.addEventListener('pagehide', handlePageHide);
    return () => {
      document.removeEventListener('visibilitychange', handleVisibilityChange);
      window.removeEventListener('pagehide', handlePageHide);
    };
  }, [environment, securityConfig, lockPrivateSpace]);

  // Auto-lock after 2 minutes of inactivity inside Private Space or Auth Gate
  useEffect(() => {
    if (environment === 'PUBLIC_CALENDAR' || !(securityConfig?.autoLockOnBackground ?? true)) {
      return;
    }

    let timeoutId: number | undefined;
    let lastMouseReset = 0;

    const resetTimer = () => {
      if (timeoutId !== undefined) {
        window.clearTimeout(timeoutId);
      }
      timeoutId = window.setTimeout(() => {
        lockPrivateSpace();
      }, INACTIVITY_TIMEOUT_MS);
    };

    const handleMouseMove = () => {
      const now = Date.now();
      if (now - lastMouseReset >= 1000) {
        lastMouseReset = now;
        resetTimer();
      }
    };

    resetTimer();
    window.addEventListener('pointerdown', resetTimer, { passive: true });
    window.addEventListener('keydown', resetTimer, { passive: true });
    window.addEventListener('touchstart', resetTimer, { passive: true });
    window.addEventListener('wheel', resetTimer, { passive: true });
    window.addEventListener('mousemove', handleMouseMove, { passive: true });

    return () => {
      if (timeoutId !== undefined) {
        window.clearTimeout(timeoutId);
      }
      window.removeEventListener('pointerdown', resetTimer);
      window.removeEventListener('keydown', resetTimer);
      window.removeEventListener('touchstart', resetTimer);
      window.removeEventListener('wheel', resetTimer);
      window.removeEventListener('mousemove', handleMouseMove);
    };
  }, [environment, securityConfig, lockPrivateSpace]);

  const handleAddPublicEvent = (eventData: Omit<PublicCalendarEvent, 'id'>) => {
    const next: PublicCalendarEvent[] = [
      ...publicEvents,
      { ...eventData, id: crypto.randomUUID() },
    ];
    setPublicEvents(next);
    savePublicEvents(next);
  };

  const handleDeletePublicEvent = (id: string) => {
    const next = publicEvents.filter((e) => e.id !== id);
    setPublicEvents(next);
    savePublicEvents(next);
  };

  const handleSecretTrigger = async () => {
    const storedConfig = await getSecurityConfig();
    setSecurityConfig(storedConfig);
    setEnvironment('AUTH_GATE');
  };

  const handleAuthenticated = (dek: CryptoKey, config: VaultSecurityConfig) => {
    setSessionDek(dek);
    setSecurityConfig(config);
    setEnvironment('PRIVATE_SPACE');
  };

  if (environment === 'AUTH_GATE') {
    return (
      <AuthGateModal
        existingConfig={securityConfig}
        onConfigChanged={setSecurityConfig}
        onAuthenticated={handleAuthenticated}
        onCancel={lockPrivateSpace}
      />
    );
  }

  if (environment === 'PRIVATE_SPACE' && sessionDek && securityConfig) {
    return (
      <PrivateSpaceDashboard
        dek={sessionDek}
        securityConfig={securityConfig}
        onSecurityConfigUpdated={setSecurityConfig}
        onLockNow={lockPrivateSpace}
      />
    );
  }

  return (
    <PublicCalendarView
      events={publicEvents}
      onAddEvent={handleAddPublicEvent}
      onDeleteEvent={handleDeletePublicEvent}
      onSecretTrigger={handleSecretTrigger}
    />
  );
}
