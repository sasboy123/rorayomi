//! SY-specific file

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use aes::Aes128;
use cbc::cipher::block_padding::Pkcs7;
use cbc::cipher::{BlockEncryptMut, KeyIvInit};
use rorayomi_download_engine::hls::{
    decrypt_aes128_cbc, parse_playlist, select_variant, sequence_iv, Playlist,
};
use rorayomi_download_engine::{
    DownloadEngine, DownloadEvent, EngineConfig, HlsOutputMode, HttpHeader, JobPayload, JobRequest,
    JobState, PageRequest,
};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;

type Aes128CbcEnc = cbc::Encryptor<Aes128>;

fn temp_dir(name: &str) -> PathBuf {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap()
        .as_nanos();
    let dir = std::env::temp_dir().join(format!("rorayomi_dl_test_{name}_{nanos}"));
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

fn encrypt_aes128_cbc(plaintext: &[u8], key: &[u8; 16], iv: &[u8; 16]) -> Vec<u8> {
    let enc = Aes128CbcEnc::new_from_slices(key, iv).unwrap();
    enc.encrypt_padded_vec_mut::<Pkcs7>(plaintext)
}

#[derive(Clone)]
struct MockResponse {
    status: u16,
    reason: &'static str,
    body: Vec<u8>,
    extra_headers: Vec<(String, String)>,
}

impl MockResponse {
    fn ok(body: Vec<u8>) -> Self {
        Self {
            status: 200,
            reason: "OK",
            body,
            extra_headers: Vec::new(),
        }
    }

    fn status(status: u16, reason: &'static str) -> Self {
        Self {
            status,
            reason,
            body: Vec::new(),
            extra_headers: Vec::new(),
        }
    }
}

async fn spawn_server<F>(handler: F) -> (String, tokio::task::JoinHandle<()>)
where
    F: Fn(String, HashMap<String, String>) -> MockResponse + Send + Sync + 'static,
{
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let handler = Arc::new(handler);

    let task = tokio::spawn(async move {
        loop {
            let Ok((mut socket, _)) = listener.accept().await else {
                break;
            };
            let handler = Arc::clone(&handler);
            tokio::spawn(async move {
                let mut buf = vec![0u8; 8192];
                let Ok(n) = socket.read(&mut buf).await else {
                    return;
                };
                if n == 0 {
                    return;
                }
                let raw = String::from_utf8_lossy(&buf[..n]);
                let mut lines = raw.split("\r\n");
                let request_line = lines.next().unwrap_or("");
                let path = request_line.split_whitespace().nth(1).unwrap_or("/").to_owned();
                let mut headers = HashMap::new();
                for line in lines {
                    if line.is_empty() {
                        break;
                    }
                    if let Some((k, v)) = line.split_once(':') {
                        headers.insert(k.trim().to_ascii_lowercase(), v.trim().to_owned());
                    }
                }

                let mut resp = handler(path, headers.clone());

                // Honor simple Range: bytes=start-[end] requests against 200 responses.
                if resp.status == 200 {
                    if let Some(range) = headers.get("range").and_then(|r| r.strip_prefix("bytes=")) {
                        if let Some((start_s, end_s)) = range.split_once('-') {
                            if let Ok(start) = start_s.parse::<usize>() {
                                let total = resp.body.len();
                                let end = if end_s.is_empty() {
                                    total.saturating_sub(1)
                                } else {
                                    end_s.parse::<usize>().unwrap_or(total.saturating_sub(1)).min(total.saturating_sub(1))
                                };
                                if start >= total || start > end {
                                    resp = MockResponse::status(416, "Range Not Satisfiable");
                                } else {
                                    resp.status = 206;
                                    resp.reason = "Partial Content";
                                    resp.body = resp.body[start..=end].to_vec();
                                    resp.extra_headers.push((
                                        "Content-Range".to_owned(),
                                        format!("bytes {start}-{end}/{total}"),
                                    ));
                                }
                            }
                        }
                    }
                }

                let mut head = format!(
                    "HTTP/1.1 {} {}\r\nContent-Length: {}\r\nConnection: close\r\n",
                    resp.status,
                    resp.reason,
                    resp.body.len()
                );
                for (k, v) in &resp.extra_headers {
                    head.push_str(&format!("{k}: {v}\r\n"));
                }
                head.push_str("\r\n");

                let _ = socket.write_all(head.as_bytes()).await;
                let _ = socket.write_all(&resp.body).await;
                let _ = socket.flush().await;
            });
        }
    });

    (format!("http://{addr}"), task)
}

async fn wait_for_terminal(engine: &DownloadEngine, job_id: &str) -> JobState {
    let mut rx = engine.subscribe();
    if let Some(job) = engine.get_job(job_id).await {
        if matches!(
            job.state,
            JobState::Completed | JobState::Failed { .. } | JobState::Cancelled
        ) {
            return job.state;
        }
    }
    tokio::time::timeout(Duration::from_secs(10), async {
        loop {
            match rx.recv().await {
                Ok(DownloadEvent::StateChanged { job_id: id, state, .. }) if id == job_id => {
                    if matches!(
                        state,
                        JobState::Completed | JobState::Failed { .. } | JobState::Cancelled
                    ) {
                        return state;
                    }
                }
                Ok(_) => {}
                Err(_) => panic!("event stream closed before terminal state"),
            }
        }
    })
    .await
    .expect("timed out waiting for job completion")
}

#[test]
fn hls_parser_selects_variant_and_decrypts_aes128() {
    let master = "\
#EXTM3U
#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
low/index.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
mid/index.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080
high/index.m3u8
";
    let Playlist::Master(variants) =
        parse_playlist(master, "https://cdn.example/master.m3u8").unwrap()
    else {
        panic!("expected master playlist");
    };
    assert_eq!(variants.len(), 3);
    assert_eq!(
        select_variant(&variants, Some(720)).uri,
        "https://cdn.example/mid/index.m3u8"
    );
    assert_eq!(
        select_variant(&variants, Some(480)).uri,
        "https://cdn.example/low/index.m3u8"
    );
    assert_eq!(
        select_variant(&variants, None).uri,
        "https://cdn.example/high/index.m3u8"
    );

    let key = [0x11u8; 16];
    let iv = sequence_iv(42);
    let plain = b"hello hls encrypted segment payload";
    let cipher = encrypt_aes128_cbc(plain, &key, &iv);
    assert_eq!(decrypt_aes128_cbc(&cipher, &key, &iv).unwrap(), plain);
}

#[tokio::test]
async fn queue_persists_priority_order_and_pause_resume() {
    let dir = temp_dir("queue");
    let state_file = dir.join("queue.json");

    let mut cfg = EngineConfig::new(&state_file);
    cfg.max_concurrent_jobs = 1;
    let engine = DownloadEngine::open(cfg.clone()).await.unwrap();

    // Enqueue without calling start() to verify deterministic state transitions & persistence.
    engine
        .enqueue(JobRequest {
            id: "low".into(),
            label: "Low priority".into(),
            priority: 0,
            payload: JobPayload::DirectFile {
                url: "https://example.com/low.mp4".into(),
                headers: vec![],
                output_path: dir.join("low.mp4").to_string_lossy().into_owned(),
            },
        })
        .await
        .unwrap();
    engine
        .enqueue(JobRequest {
            id: "high".into(),
            label: "High priority".into(),
            priority: 10,
            payload: JobPayload::DirectFile {
                url: "https://example.com/high.mp4".into(),
                headers: vec![],
                output_path: dir.join("high.mp4").to_string_lossy().into_owned(),
            },
        })
        .await
        .unwrap();

    let jobs = engine.list_jobs().await;
    assert_eq!(jobs[0].id, "high");
    assert_eq!(jobs[1].id, "low");

    engine.pause("high").await.unwrap();
    assert_eq!(engine.get_job("high").await.unwrap().state, JobState::Paused);

    // Reopen from disk and verify state survived.
    let reopened = DownloadEngine::open(cfg).await.unwrap();
    assert_eq!(reopened.get_job("high").await.unwrap().state, JobState::Paused);
    reopened.resume("high").await.unwrap();
    assert_eq!(reopened.get_job("high").await.unwrap().state, JobState::Queued);
    reopened.cancel("low").await.unwrap();
    assert_eq!(reopened.get_job("low").await.unwrap().state, JobState::Cancelled);
    reopened.remove("low").await.unwrap();
    assert!(reopened.get_job("low").await.is_none());

    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn direct_file_resumes_part_and_retries_transient_503() {
    let dir = temp_dir("resume");
    let full_payload: Vec<u8> = (0..4096u32).map(|i| (i % 251) as u8).collect();
    let payload_for_server = full_payload.clone();
    let hits = Arc::new(AtomicUsize::new(0));
    let hits_for_server = Arc::clone(&hits);

    let (base, server) = spawn_server(move |path, headers| {
        if path != "/ep1.mp4" {
            return MockResponse::status(404, "Not Found");
        }
        let n = hits_for_server.fetch_add(1, Ordering::SeqCst);
        if n == 0 {
            return MockResponse::status(503, "Service Unavailable");
        }
        assert_eq!(
            headers.get("referer").map(String::as_str),
            Some("https://anime.example/")
        );
        MockResponse::ok(payload_for_server.clone())
    })
    .await;

    let target = dir.join("ep1.mp4");
    let part = dir.join("ep1.mp4.part");
    std::fs::write(&part, &full_payload[..1000]).unwrap();

    let mut cfg = EngineConfig::new(dir.join("queue.json"));
    cfg.retry_base_delay_ms = 20;
    let engine = DownloadEngine::open(cfg).await.unwrap();
    engine.start().await;

    engine
        .enqueue(JobRequest {
            id: "ep1".into(),
            label: "Episode 1".into(),
            priority: 0,
            payload: JobPayload::DirectFile {
                url: format!("{base}/ep1.mp4"),
                headers: vec![HttpHeader {
                    name: "Referer".into(),
                    value: "https://anime.example/".into(),
                }],
                output_path: target.to_string_lossy().into_owned(),
            },
        })
        .await
        .unwrap();

    let final_state = wait_for_terminal(&engine, "ep1").await;
    assert_eq!(final_state, JobState::Completed);
    assert!(hits.load(Ordering::SeqCst) >= 2);
    assert_eq!(std::fs::read(&target).unwrap(), full_payload);
    assert!(!part.exists());

    engine.shutdown().await;
    server.abort();
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn manga_pages_batch_downloads_in_order() {
    let dir = temp_dir("manga");
    let (base, server) = spawn_server(|path, _| match path.as_str() {
        "/p1.jpg" => MockResponse::ok(b"page-one".to_vec()),
        "/p2.jpg" => MockResponse::ok(b"page-two".to_vec()),
        _ => MockResponse::status(404, "Not Found"),
    })
    .await;

    let engine = DownloadEngine::open(EngineConfig::new(dir.join("queue.json")))
        .await
        .unwrap();
    engine.start().await;

    let out_dir = dir.join("ch1");
    engine
        .enqueue(JobRequest {
            id: "ch1".into(),
            label: "Chapter 1".into(),
            priority: 0,
            payload: JobPayload::MangaPages {
                output_dir: out_dir.to_string_lossy().into_owned(),
                pages: vec![
                    PageRequest {
                        index: 1,
                        url: format!("{base}/p2.jpg"),
                        headers: vec![],
                        filename: "002.jpg".into(),
                    },
                    PageRequest {
                        index: 0,
                        url: format!("{base}/p1.jpg"),
                        headers: vec![],
                        filename: "001.jpg".into(),
                    },
                ],
            },
        })
        .await
        .unwrap();

    assert_eq!(wait_for_terminal(&engine, "ch1").await, JobState::Completed);
    let output = engine.get_job("ch1").await.unwrap().output.unwrap();
    assert_eq!(output.artifact_paths.len(), 2);
    assert!(output.artifact_paths[0].ends_with("001.jpg"));
    assert!(output.artifact_paths[1].ends_with("002.jpg"));
    assert_eq!(std::fs::read(&output.artifact_paths[0]).unwrap(), b"page-one");
    assert_eq!(std::fs::read(&output.artifact_paths[1]).unwrap(), b"page-two");

    engine.shutdown().await;
    server.abort();
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn hls_aes128_concat_and_remux_flag() {
    let dir = temp_dir("hls");
    let key = [0x42u8; 16];
    let seg0_plain = b"TS_SEGMENT_0_DATA_".repeat(8);
    let seg1_plain = b"TS_SEGMENT_1_DATA_".repeat(8);
    let seg0_enc = encrypt_aes128_cbc(&seg0_plain, &key, &sequence_iv(10));
    let explicit_iv = [0xABu8; 16];
    let seg1_enc = encrypt_aes128_cbc(&seg1_plain, &key, &explicit_iv);

    let key_vec = key.to_vec();
    let s0 = seg0_enc.clone();
    let s1 = seg1_enc.clone();
    let media_m3u8 = "\
#EXTM3U
#EXT-X-VERSION:3
#EXT-X-TARGETDURATION:6
#EXT-X-MEDIA-SEQUENCE:10
#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"
#EXTINF:5.0,
seg0.ts
#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0xabababababababababababababababab
#EXTINF:5.0,
seg1.ts
#EXT-X-ENDLIST
";
    let master_m3u8 = "\
#EXTM3U
#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=640x360
low.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1280x720
hd/media.m3u8
";

    let (base, server) = spawn_server(move |path, _| match path.as_str() {
        "/master.m3u8" => MockResponse::ok(master_m3u8.as_bytes().to_vec()),
        "/hd/media.m3u8" => MockResponse::ok(media_m3u8.as_bytes().to_vec()),
        "/hd/key.bin" => MockResponse::ok(key_vec.clone()),
        "/hd/seg0.ts" => MockResponse::ok(s0.clone()),
        "/hd/seg1.ts" => MockResponse::ok(s1.clone()),
        _ => MockResponse::status(404, "Not Found"),
    })
    .await;

    let engine = DownloadEngine::open(EngineConfig::new(dir.join("queue.json")))
        .await
        .unwrap();
    engine.start().await;

    let out_dir = dir.join("ep_hls");
    engine
        .enqueue(JobRequest {
            id: "hls1".into(),
            label: "Anime HLS".into(),
            priority: 0,
            payload: JobPayload::HlsStream {
                playlist_url: format!("{base}/master.m3u8"),
                headers: vec![],
                output_dir: out_dir.to_string_lossy().into_owned(),
                output_stem: "episode".into(),
                preferred_height: Some(720),
                output_mode: HlsOutputMode::ConcatenatedWithRemux,
            },
        })
        .await
        .unwrap();

    assert_eq!(wait_for_terminal(&engine, "hls1").await, JobState::Completed);
    let output = engine.get_job("hls1").await.unwrap().output.unwrap();
    assert!(output.needs_remux);
    assert!(output.primary_path.ends_with("episode.ts"));
    assert!(output.remux_target_path.as_deref().unwrap().ends_with("episode.mp4"));

    let mut expected = seg0_plain.clone();
    expected.extend_from_slice(&seg1_plain);
    assert_eq!(std::fs::read(&output.primary_path).unwrap(), expected);
    // Intermediate segment files are cleaned up after concatenation.
    assert!(!out_dir.join("episode_seg_00000.ts").exists());

    // Also test Segments mode writes decrypted local playlist without EXT-X-KEY.
    let seg_dir = dir.join("ep_segs");
    engine
        .enqueue(JobRequest {
            id: "hls_seg".into(),
            label: "Anime HLS Segments".into(),
            priority: 0,
            payload: JobPayload::HlsStream {
                playlist_url: format!("{base}/master.m3u8"),
                headers: vec![],
                output_dir: seg_dir.to_string_lossy().into_owned(),
                output_stem: "episode".into(),
                preferred_height: Some(720),
                output_mode: HlsOutputMode::Segments,
            },
        })
        .await
        .unwrap();

    assert_eq!(wait_for_terminal(&engine, "hls_seg").await, JobState::Completed);
    let seg_out = engine.get_job("hls_seg").await.unwrap().output.unwrap();
    assert!(!seg_out.needs_remux);
    let local_m3u8 = std::fs::read_to_string(&seg_out.primary_path).unwrap();
    assert!(!local_m3u8.contains("#EXT-X-KEY"));
    assert!(local_m3u8.contains("episode_seg_00000.ts"));

    engine.shutdown().await;
    server.abort();
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn hls_fmp4_outputs_mp4_without_remux() {
    let dir = temp_dir("fmp4");
    let media_m3u8 = "\
#EXTM3U
#EXT-X-VERSION:7
#EXT-X-TARGETDURATION:4
#EXT-X-MAP:URI=\"init.mp4\"
#EXTINF:4.0,
chunk0.m4s
#EXT-X-ENDLIST
";
    let (base, server) = spawn_server(move |path, _| match path.as_str() {
        "/fmp4.m3u8" => MockResponse::ok(media_m3u8.as_bytes().to_vec()),
        "/init.mp4" => MockResponse::ok(b"FTYP_INIT_".to_vec()),
        "/chunk0.m4s" => MockResponse::ok(b"MOOF_MDAT_0".to_vec()),
        _ => MockResponse::status(404, "Not Found"),
    })
    .await;

    let engine = DownloadEngine::open(EngineConfig::new(dir.join("queue.json")))
        .await
        .unwrap();
    engine.start().await;

    let out_dir = dir.join("ep_fmp4");
    engine
        .enqueue(JobRequest {
            id: "fmp4".into(),
            label: "fMP4 Episode".into(),
            priority: 0,
            payload: JobPayload::HlsStream {
                playlist_url: format!("{base}/fmp4.m3u8"),
                headers: vec![],
                output_dir: out_dir.to_string_lossy().into_owned(),
                output_stem: "episode".into(),
                preferred_height: None,
                output_mode: HlsOutputMode::ConcatenatedWithRemux,
            },
        })
        .await
        .unwrap();

    assert_eq!(wait_for_terminal(&engine, "fmp4").await, JobState::Completed);
    let output = engine.get_job("fmp4").await.unwrap().output.unwrap();
    assert!(!output.needs_remux);
    assert!(output.primary_path.ends_with("episode.mp4"));
    assert_eq!(std::fs::read(&output.primary_path).unwrap(), b"FTYP_INIT_MOOF_MDAT_0");

    engine.shutdown().await;
    server.abort();
    let _ = std::fs::remove_dir_all(&dir);
}
