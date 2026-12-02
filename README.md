# PayGuard

장애와 대규모 동시 요청에도 돈이 틀리지 않는 **간편 송금·결제·정산 플랫폼 + 보안 클라우드 인프라** 포트폴리오 프로젝트입니다.

## 핵심 목표 (KPI)
- **정합성**: 동시 송금/출금 500건 요청 시 초과 출금·중복 결제 0건
- **성능**: 거래내역 조회 응답속도 50% 이상 단축 (인덱스 튜닝 + Redis 캐싱)
- **안정성**: 외부 PG/은행 장애 시 서킷 브레이커로 3초 내 차단
- **인프라**: Terraform 보안 네트워크(Public/Private 분리) + GitOps 무중단 배포 + 모니터링/알람

## 로컬 실행 방법

1. MySQL · Redis 실행
```bash
docker compose up -d
```

2. 애플리케이션 실행
```bash
./gradlew bootRun
```

3. 헬스 체크
```bash
curl http://localhost:8080/actuator/health
```

## 6주 로드맵
- [ ] **1주차**: 프로젝트 세팅, Docker Compose, ERD & 기본 계좌/송금 API
- [ ] **2주차**: 동시성 제어(비관적 락 vs Redisson 분산 락 비교), 멱등성 키
- [ ] **3주차**: 외부 모의 서버 + 서킷 브레이커, Spring Batch 일일 정산, 조회 성능 튜닝
- [ ] **4주차**: Terraform AWS VPC(Public/Private 분리) + HTTPS + 멀티스테이지 Docker
- [ ] **5주차**: GitHub Actions(테스트·Trivy) + ArgoCD 무중단 배포 + Prometheus/Grafana/Slack 알람
- [ ] **6주차**: k6 실제 환경 부하 테스트, FinOps 비용 산출, 최종 문서화
