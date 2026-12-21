import JSZip from 'jszip';
import type { AndroidProjectFile } from '../types';

const rawModules = import.meta.glob<string>('/android-project/**/*', {
  query: '?raw',
  import: 'default',
  eager: true,
});

function categorizeFile(relPath: string): AndroidProjectFile['category'] {
  if (relPath.includes('/security/')) return 'Keselamatan (Security)';
  if (relPath.includes('/storage/') || relPath.includes('/data/')) return 'Storan & Pangkalan Data';
  if (relPath.includes('/ui/') || relPath.endsWith('MainActivity.kt')) return 'Antara Muka (Compose UI)';
  if (relPath.includes('/test/') || relPath.endsWith('README.md')) return 'Ujian & Dokumentasi';
  return 'Gradle & Config';
}

export function getAndroidProjectFiles(): AndroidProjectFile[] {
  const files: AndroidProjectFile[] = Object.entries(rawModules).map(([fullPath, content]) => {
    const relPath = fullPath.replace(/^\/android-project\//, '');
    const parts = relPath.split('/');
    return {
      path: relPath,
      name: parts[parts.length - 1],
      category: categorizeFile(relPath),
      content,
    };
  });

  return files.sort((a, b) => a.path.localeCompare(b.path));
}

export async function downloadAndroidProjectZip(): Promise<void> {
  const files = getAndroidProjectFiles();
  const zip = new JSZip();
  const root = zip.folder('KALENDAR_P_Android');

  if (!root) {
    throw new Error('Gagal membina arkib ZIP projek Android.');
  }

  for (const file of files) {
    root.file(file.path, file.content);
  }

  const blob = await zip.generateAsync({ type: 'blob' });
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = 'KALENDAR_P_Android_Kotlin.zip';
  document.body.appendChild(link);
  link.click();
  document.body.removeChild(link);
  setTimeout(() => URL.revokeObjectURL(url), 5_000);
}
