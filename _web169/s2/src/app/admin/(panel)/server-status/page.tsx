import { ServerStatusBoard } from "@/components/admin/ServerStatusBoard";

export const metadata = { title: "서버 상태 · 관리자 · LFTALL" };

// 서버 · DB · 요청 수 · 예약 작업 · Lightsail/R2 사용량 (#169, 서버 lftall-api #183) — 모든 관리자
export default function AdminServerStatusPage() {
  return (
    <main className="w-full max-w-[1280px] px-4 pb-24 pt-5 sm:px-7 sm:pt-6">
      <ServerStatusBoard />
    </main>
  );
}
