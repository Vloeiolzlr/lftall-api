package com.lftall.ops;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.lang.reflect.Method;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.config.TaskExecutionOutcome;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

import com.lftall.ops.DbStatsRepository.JobLock;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/** 이 앱 서버 상태 (#183) — JVM · 컨테이너 메모리 · CPU · 디스크 · 연결 풀 · 예약 작업 */
@Component
public class SystemProbe {

	/**
	 * cpu · processCpu = 0~1 (최근 사용률, 모르면 null). memoryTotal = 컨테이너 메모리 한도.
	 * heapAfterGc = 마지막 GC 직후 남은 힙 (실제로 쓰는 양에 가까움, 경고 기준)
	 */
	public record Jvm(Instant startedAt, long uptimeSeconds, String javaVersion, int cpus, Double cpu,
			Double processCpu, long memoryTotal, long memoryFree, long heapUsed, long heapAfterGc, long heapMax,
			int threads) {
	}

	public record Disk(String path, long totalBytes, long freeBytes) {
	}

	/** 앱 ↔ PgBouncer 연결 풀 (Hikari). waiting = 연결을 기다리는 요청 수 */
	public record Pool(int active, int idle, int total, int max, int waiting) {
	}

	/**
	 * 예약 작업 하나. id = 클래스.메서드 (예: BoardJob.run), lock = ShedLock 이름 (없으면 null).
	 * lastStartAt = 마지막 시작 (이 서버 기록 · ShedLock 기록 중 늦은 것). status = 이 서버가 켜진 뒤 마지막 결과
	 * (RUNNING · OK · FAILED, 아직 안 돌았으면 null). error = 실패 이유 앞 200자
	 */
	public record Job(String id, String lock, Instant lastStartAt, String status, String error, Instant nextAt) {
	}

	private final DataSource dataSource;
	private final List<ScheduledTaskHolder> holders;
	private final DbStatsRepository db;
	private final String diskPath;

	public SystemProbe(DataSource dataSource, List<ScheduledTaskHolder> holders, DbStatsRepository db,
			@Value("${lftall.ops.disk-path:/}") String diskPath) {
		this.dataSource = dataSource;
		this.holders = holders;
		this.db = db;
		this.diskPath = diskPath;
	}

	public Jvm jvm() {
		var rt = ManagementFactory.getRuntimeMXBean();
		var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
		long afterGc = 0;
		for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
			MemoryUsage u = p.getCollectionUsage();
			if (p.getType() == MemoryType.HEAP && u != null) {
				afterGc += u.getUsed();
			}
		}
		Double cpu = null, processCpu = null;
		long memTotal = 0, memFree = 0;
		if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
			cpu = ratio(os.getCpuLoad());
			processCpu = ratio(os.getProcessCpuLoad());
			memTotal = os.getTotalMemorySize();
			memFree = os.getFreeMemorySize();
		}
		return new Jvm(Instant.ofEpochMilli(rt.getStartTime()), rt.getUptime() / 1000, Runtime.version().toString(),
				Runtime.getRuntime().availableProcessors(), cpu, processCpu, memTotal, memFree, heap.getUsed(),
				afterGc, heap.getMax(), ManagementFactory.getThreadMXBean().getThreadCount());
	}

	public Disk disk() {
		File f = new File(diskPath);
		return new Disk(diskPath, f.getTotalSpace(), f.getUsableSpace());
	}

	/** Hikari 가 아니면 null */
	public Pool pool() {
		try {
			if (dataSource.isWrapperFor(HikariDataSource.class)) {
				HikariDataSource h = dataSource.unwrap(HikariDataSource.class);
				HikariPoolMXBean p = h.getHikariPoolMXBean();
				if (p != null) {
					return new Pool(p.getActiveConnections(), p.getIdleConnections(), p.getTotalConnections(),
							h.getMaximumPoolSize(), p.getThreadsAwaitingConnection());
				}
			}
		} catch (SQLException e) {
			// 풀 정보만 못 보여줌
		}
		return null;
	}

	public List<Job> jobs() {
		Map<String, JobLock> locks = db.jobLocks().stream()
				.collect(Collectors.toMap(JobLock::name, Function.identity()));
		List<Job> out = new ArrayList<>();
		for (ScheduledTaskHolder holder : holders) {
			for (ScheduledTask t : holder.getScheduledTasks()) {
				Method m = method(t.getTask().getRunnable().toString());
				if (m == null) {
					continue;
				}
				Class<?> type = m.getDeclaringClass();
				SchedulerLock lock = AnnotatedElementUtils.findMergedAnnotation(m, SchedulerLock.class);
				String lockName = lock == null ? null : lock.name();
				JobLock dbLock = lockName == null ? null : locks.get(lockName);

				TaskExecutionOutcome o = t.getTask().getLastExecutionOutcome();
				Instant last = o.executionTime();
				if (dbLock != null && (last == null || dbLock.lockedAt().isAfter(last))) {
					last = dbLock.lockedAt();
				}
				String status = switch (o.status()) {
					case STARTED -> "RUNNING";
					case SUCCESS -> "OK";
					case ERROR -> "FAILED";
					default -> null;
				};
				String error = null;
				if (o.throwable() != null) {
					Throwable e = o.throwable();
					error = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
					error = error.length() > 200 ? error.substring(0, 200) : error;
				}
				out.add(new Job(type.getSimpleName() + "." + m.getName(), lockName, last, status, error,
						t.nextExecution()));
			}
		}
		out.sort(Comparator.comparing(Job::id));
		return out;
	}

	/** Task 가 작업을 감싸고 있어서 이름 (패키지.클래스.메서드) 으로 메서드를 찾음. 못 찾으면 null */
	private static Method method(String desc) {
		int dot = desc.lastIndexOf('.');
		if (dot < 0 || !ClassUtils.isPresent(desc.substring(0, dot), null)) {
			return null;
		}
		Class<?> type = ClassUtils.getUserClass(ClassUtils.resolveClassName(desc.substring(0, dot), null));
		return ReflectionUtils.findMethod(type, desc.substring(dot + 1));
	}

	private static Double ratio(double v) {
		return v < 0 || Double.isNaN(v) ? null : v;
	}

}
