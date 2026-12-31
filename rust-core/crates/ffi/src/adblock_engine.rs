//! SY-specific file
//! Thread-safe wrapper around Brave's `adblock-rust` engine for WebView filtering.

use std::sync::{Arc, RwLock};

use adblock::lists::{FilterSet, ParseOptions};
use adblock::request::Request;
use adblock::Engine;

use crate::FfiDownloadError;

struct AdblockState {
    engine: Engine,
    rule_count: u32,
}

fn build_engine(rules_text: Vec<String>) -> (Engine, u32) {
    let mut filter_set = FilterSet::new(false);
    let opts = ParseOptions::default();
    let mut rule_count: u32 = 0;

    for text in rules_text {
        rule_count = rule_count.saturating_add(
            text.lines()
                .filter(|line| {
                    let trimmed = line.trim();
                    !trimmed.is_empty() && !trimmed.starts_with('!') && !trimmed.starts_with('[')
                })
                .count() as u32,
        );
        filter_set.add_filter_list(text, opts);
    }

    (Engine::new_with_filter_set(filter_set), rule_count)
}

#[derive(uniffi::Object)]
pub struct AdblockEngineHandle {
    state: RwLock<AdblockState>,
}

#[uniffi::export]
impl AdblockEngineHandle {
    #[uniffi::constructor]
    pub fn from_lists(rules_text: Vec<String>) -> Arc<Self> {
        let (engine, rule_count) = build_engine(rules_text);
        Arc::new(Self {
            state: RwLock::new(AdblockState { engine, rule_count }),
        })
    }

    #[uniffi::constructor]
    pub fn from_serialized(bytes: Vec<u8>, rule_count: u32) -> Result<Arc<Self>, FfiDownloadError> {
        let mut engine = Engine::default();
        engine
            .deserialize(&bytes)
            .map_err(|e| FfiDownloadError::Engine {
                detail: format!("failed to deserialize adblock engine: {e}"),
            })?;
        Ok(Arc::new(Self {
            state: RwLock::new(AdblockState { engine, rule_count }),
        }))
    }

    pub fn reload_lists(&self, rules_text: Vec<String>) -> u32 {
        let (engine, rule_count) = build_engine(rules_text);
        if let Ok(mut guard) = self.state.write() {
            guard.engine = engine;
            guard.rule_count = rule_count;
        }
        rule_count
    }

    pub fn serialize(&self) -> Result<Vec<u8>, FfiDownloadError> {
        let guard = self.state.read().map_err(|_| FfiDownloadError::Engine {
            detail: "adblock engine lock poisoned".to_string(),
        })?;
        Ok(guard.engine.serialize())
    }

    pub fn should_block(&self, url: String, source_url: String, request_type: String) -> bool {
        let Ok(request) = Request::new(&url, &source_url, &request_type, "get") else {
            return false;
        };
        let Ok(guard) = self.state.read() else {
            return false;
        };
        let result = guard.engine.check_network_request(&request);
        result.filter.is_some() && result.exception.is_none()
    }

    pub fn cosmetic_css(&self, url: String) -> String {
        let Ok(guard) = self.state.read() else {
            return String::new();
        };
        let resources = guard.engine.url_cosmetic_resources(&url);
        if resources.hide_selectors.is_empty() {
            return String::new();
        }
        let mut selectors: Vec<&str> = resources.hide_selectors.iter().map(String::as_str).collect();
        // Keep injected stylesheet compact so WebView layout stays snappy on mobile.
        if selectors.len() > 2000 {
            selectors.truncate(2000);
        }
        format!("{}{{display:none!important;visibility:hidden!important;}}", selectors.join(","))
    }

    pub fn rule_count(&self) -> u32 {
        self.state.read().map(|g| g.rule_count).unwrap_or(0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn blocks_matching_network_rule_and_respects_exception() {
        let rules = vec![
            "! EasyList sample\n||doubleclick.net^\n||ads.example.com^\n@@||good.ads.example.com^\nexample.com##.ad-banner\n".to_string(),
        ];
        let handle = AdblockEngineHandle::from_lists(rules);
        assert!(handle.rule_count() >= 4);
        assert!(handle.should_block(
            "https://stats.doubleclick.net/pixel.js".to_string(),
            "https://example.com/watch".to_string(),
            "script".to_string(),
        ));
        assert!(!handle.should_block(
            "https://good.ads.example.com/player.js".to_string(),
            "https://example.com/watch".to_string(),
            "script".to_string(),
        ));
        assert!(!handle.should_block(
            "https://cdn.example.com/video.m3u8".to_string(),
            "https://example.com/watch".to_string(),
            "xmlhttprequest".to_string(),
        ));
        let css = handle.cosmetic_css("https://example.com/watch".to_string());
        assert!(css.contains(".ad-banner"));
    }

    #[test]
    fn serializes_and_restores_engine() {
        let rules = vec!["||popads.net^\n||adsterra.com^\n".to_string()];
        let original = AdblockEngineHandle::from_lists(rules);
        let bytes = original.serialize().expect("serialize failed");
        let restored =
            AdblockEngineHandle::from_serialized(bytes, original.rule_count()).expect("deserialize failed");
        assert!(restored.should_block(
            "https://serve.popads.net/pop.js".to_string(),
            "https://anime.example/ep/1".to_string(),
            "script".to_string(),
        ));
        assert!(!restored.should_block(
            "https://anime.example/stream.mp4".to_string(),
            "https://anime.example/ep/1".to_string(),
            "media".to_string(),
        ));
    }
}
