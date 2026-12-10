use std::fmt::Display;

use chrono::{DateTime, Datelike, NaiveDate, TimeZone, Utc};
use serde::{Deserialize, Deserializer};

use crate::title::{find_links, link_target};

pub const MAX_COMMENT_IMAGES: usize = 4;
const PREVIEWED_SCHEME: &str = "https://";

#[derive(Clone, Copy, Debug, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Via {
    App,
    Mcp,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum EventKind {
    Created,
    Completed,
    Reopened,
}

impl EventKind {
    #[must_use]
    pub fn label(self) -> &'static str {
        match self {
            EventKind::Created => "Created",
            EventKind::Completed => "Completed",
            EventKind::Reopened => "Reopened",
        }
    }
}

pub(crate) fn utc<'de, D: Deserializer<'de>>(deserializer: D) -> Result<DateTime<Utc>, D::Error> {
    let text = String::deserialize(deserializer)?;
    DateTime::parse_from_rfc3339(&text)
        .map(|at| at.with_timezone(&Utc))
        .map_err(serde::de::Error::custom)
}

#[derive(Clone, Debug, PartialEq, Eq, Deserialize)]
pub struct CommentImage {
    pub id: String,
    pub url: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Deserialize)]
pub struct LinkPreview {
    pub url: String,
    pub title: Option<String>,
    pub image: Option<String>,
}

#[must_use]
pub fn may_have_link(body: &str) -> bool {
    body.as_bytes()
        .windows(PREVIEWED_SCHEME.len())
        .any(|part| part.eq_ignore_ascii_case(PREVIEWED_SCHEME.as_bytes()))
}

#[derive(Clone, Debug, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Comment {
    pub id: u64,
    pub body: String,
    pub via: Via,
    #[serde(deserialize_with = "utc")]
    pub at: DateTime<Utc>,
    pub edited_at: Option<String>,
    #[serde(default)]
    pub images: Vec<CommentImage>,
}

#[derive(Clone, Debug, PartialEq, Eq, Deserialize)]
#[serde(tag = "type", rename_all = "lowercase")]
pub enum TimelineItem {
    Event {
        kind: EventKind,
        #[serde(deserialize_with = "utc")]
        at: DateTime<Utc>,
    },
    Comment(Comment),
}

#[derive(Clone, Debug, PartialEq, Eq, Deserialize)]
pub struct Timeline {
    pub items: Vec<TimelineItem>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Entry {
    Logged(TimelineItem),
    Pending {
        ticket: u64,
        body: String,
        at: DateTime<Utc>,
        images: Vec<CommentImage>,
    },
}

impl Entry {
    #[must_use]
    pub fn at(&self) -> DateTime<Utc> {
        match self {
            Entry::Logged(
                TimelineItem::Event { at, .. } | TimelineItem::Comment(Comment { at, .. }),
            )
            | Entry::Pending { at, .. } => *at,
        }
    }

    #[must_use]
    pub fn is_written(&self) -> bool {
        !matches!(self, Entry::Logged(TimelineItem::Event { .. }))
    }
}

#[must_use]
pub fn image_count(count: usize) -> String {
    if count == 1 {
        "1 image".to_owned()
    } else {
        format!("{count} images")
    }
}

#[must_use]
pub fn sole_link_of(body: &str) -> Option<String> {
    let text = body.trim();
    match find_links(text).as_slice() {
        [link] if link.start == 0 && link.end == text.len() && link_target(&link.url).is_some() => {
            Some(link.url.clone())
        }
        _ => None,
    }
}

#[must_use]
pub fn link_path(url: &str) -> Option<&str> {
    let rest = url.find("://").map_or(url, |at| &url[at + 3..]);
    let path = rest.find(['/', '?', '#']).map_or("", |at| &rest[at..]);
    (!matches!(path, "" | "/")).then_some(path)
}

#[derive(Debug, PartialEq, Eq)]
pub struct Day<'a> {
    pub label: String,
    pub entries: Vec<(&'a Entry, String)>,
}

#[must_use]
pub fn clock_time<Tz: TimeZone>(at: DateTime<Utc>, zone: &Tz) -> String
where
    Tz::Offset: Display,
{
    at.with_timezone(zone).format("%H:%M").to_string()
}

fn day_label(date: NaiveDate, today: NaiveDate) -> String {
    if date == today {
        "Today".to_owned()
    } else if today.pred_opt() == Some(date) {
        "Yesterday".to_owned()
    } else if date.year() == today.year() {
        date.format("%b %-d").to_string()
    } else {
        date.format("%b %-d, %Y").to_string()
    }
}

#[must_use]
pub fn by_day<'a, Tz: TimeZone>(entries: &'a [Entry], now: DateTime<Utc>, zone: &Tz) -> Vec<Day<'a>>
where
    Tz::Offset: Display,
{
    let today = now.with_timezone(zone).date_naive();
    let mut days: Vec<Day<'a>> = Vec::new();
    let mut current = None;
    for entry in entries {
        let at = entry.at();
        let date = at.with_timezone(zone).date_naive();
        if current != Some(date) {
            days.push(Day {
                label: day_label(date, today),
                entries: Vec::new(),
            });
            current = Some(date);
        }
        if let Some(day) = days.last_mut() {
            day.entries.push((entry, clock_time(at, zone)));
        }
    }
    days
}

#[cfg(test)]
mod tests {
    use chrono::FixedOffset;

    use super::*;

    fn tokyo() -> FixedOffset {
        FixedOffset::east_opt(9 * 3600).unwrap()
    }

    fn time(text: &str) -> DateTime<Utc> {
        DateTime::parse_from_rfc3339(text)
            .unwrap()
            .with_timezone(&Utc)
    }

    fn event(at: &str) -> Entry {
        Entry::Logged(TimelineItem::Event {
            kind: EventKind::Completed,
            at: time(at),
        })
    }

    #[test]
    fn reads_server_times_with_or_without_milliseconds_since_events_and_comments_are_stored_differently()
     {
        let timeline: Timeline = serde_json::from_str(
            r#"{"items":[
                {"type":"event","kind":"created","at":"2026-11-16T02:19:55Z"},
                {"type":"comment","id":3,"body":"asked\nB","via":"mcp","at":"2026-11-16T02:19:55.282Z","editedAt":null},
                {"type":"comment","id":4,"body":"done","via":"app","at":"2026-11-16T03:00:00.000Z","editedAt":"2026-11-16T03:05:00.000Z","images":[]}
            ]}"#,
        )
        .unwrap();

        assert_eq!(
            timeline.items,
            [
                TimelineItem::Event {
                    kind: EventKind::Created,
                    at: time("2026-11-16T02:19:55Z"),
                },
                TimelineItem::Comment(Comment {
                    id: 3,
                    body: "asked\nB".into(),
                    via: Via::Mcp,
                    at: time("2026-11-16T02:19:55.282Z"),
                    edited_at: None,
                    images: Vec::new(),
                }),
                TimelineItem::Comment(Comment {
                    id: 4,
                    body: "done".into(),
                    via: Via::App,
                    at: time("2026-11-16T03:00:00Z"),
                    edited_at: Some("2026-11-16T03:05:00.000Z".into()),
                    images: Vec::new(),
                }),
            ]
        );
        assert!(time("2026-11-16T02:19:55.282Z") > time("2026-11-16T02:19:55Z"));
    }

    #[test]
    fn reads_the_pictures_of_a_comment_in_the_order_the_member_chose_them() {
        let timeline: Timeline = serde_json::from_str(
            r#"{"items":[
                {"type":"comment","id":5,"body":"","via":"app","at":"2026-11-16T03:00:00.000Z","editedAt":null,
                 "images":[{"id":"b2","url":"/api/v1/comment-images/b2"},{"id":"a1","url":"/api/v1/comment-images/a1"}]}
            ]}"#,
        )
        .unwrap();

        let [TimelineItem::Comment(comment)] = timeline.items.as_slice() else {
            panic!("expected one comment");
        };
        let ids: Vec<&str> = comment
            .images
            .iter()
            .map(|image| image.id.as_str())
            .collect();
        assert_eq!(ids, ["b2", "a1"]);
        assert_eq!(comment.images[0].url, "/api/v1/comment-images/b2");
    }

    #[test]
    fn only_a_comment_with_an_https_address_in_any_case_may_have_a_card_so_the_others_never_ask_the_server()
     {
        assert!(may_have_link("read https://example.com/article later"));
        assert!(may_have_link("see [the form](HTTPS://Example.com/form)"));
        assert!(!may_have_link("http://example.com/plain"));
        assert!(!may_have_link("call the dentist at example.com"));
        assert!(!may_have_link("https:/example.com"));
        assert!(!may_have_link(""));
    }

    #[test]
    fn counts_the_pictures_in_words_for_a_comment_that_has_no_text_to_quote() {
        assert_eq!(image_count(1), "1 image");
        assert_eq!(image_count(3), "3 images");
    }

    #[test]
    fn a_comment_that_is_only_a_link_is_told_apart_so_its_card_can_stand_in_for_the_bare_address() {
        assert_eq!(
            sole_link_of("  https://example.com/article\n").as_deref(),
            Some("https://example.com/article")
        );
    }

    #[test]
    fn words_around_a_link_or_a_second_link_keep_the_comment_as_text_so_nothing_written_is_hidden()
    {
        assert_eq!(sole_link_of("read https://example.com/article later"), None);
        assert_eq!(
            sole_link_of("https://example.com/a https://example.com/b"),
            None
        );
        assert_eq!(sole_link_of("[the form](https://example.com/form)"), None);
        assert_eq!(sole_link_of(""), None);
    }

    #[test]
    fn a_lone_address_that_cannot_be_opened_stays_as_text_instead_of_vanishing_without_a_card() {
        assert_eq!(sole_link_of("https://[oops"), None);
    }

    #[test]
    fn a_card_without_a_page_title_says_where_on_the_site_the_link_goes() {
        assert_eq!(
            link_path("https://example.com/docs/setup?lang=ja"),
            Some("/docs/setup?lang=ja")
        );
        assert_eq!(link_path("https://example.com#top"), Some("#top"));
    }

    #[test]
    fn a_link_to_the_front_page_has_no_path_to_repeat_under_the_site_name() {
        assert_eq!(link_path("https://example.com"), None);
        assert_eq!(link_path("https://example.com/"), None);
    }

    #[test]
    fn refuses_a_timeline_with_a_time_it_cannot_read_instead_of_filing_the_entry_under_a_made_up_day()
     {
        let read = serde_json::from_str::<Timeline>(
            r#"{"items":[{"type":"event","kind":"created","at":"yesterday"}]}"#,
        );

        assert!(read.is_err());
    }

    #[test]
    fn groups_the_log_by_the_members_own_days_so_a_comment_written_after_midnight_there_is_not_filed_under_the_day_before()
     {
        let now = time("2026-11-16T03:00:00Z");
        let entries = [event("2026-11-15T14:30:00Z"), event("2026-11-15T15:30:00Z")];

        let days = by_day(&entries, now, &tokyo());

        let shown: Vec<(&str, Vec<&str>)> = days
            .iter()
            .map(|day| {
                (
                    day.label.as_str(),
                    day.entries.iter().map(|(_, time)| time.as_str()).collect(),
                )
            })
            .collect();
        assert_eq!(
            shown,
            [("Yesterday", vec!["23:30"]), ("Today", vec!["00:30"])]
        );
    }

    #[test]
    fn names_older_days_by_date_and_adds_the_year_only_when_it_is_not_this_year_so_the_labels_stay_short()
     {
        let now = time("2026-11-16T03:00:00Z");
        let entries = [
            event("2025-12-31T01:00:00Z"),
            event("2026-11-12T00:14:00.123Z"),
        ];

        let labels: Vec<String> = by_day(&entries, now, &tokyo())
            .into_iter()
            .map(|day| day.label)
            .collect();

        assert_eq!(labels, ["Dec 31, 2025", "Nov 12"]);
    }

    #[test]
    fn shows_times_on_a_24_hour_clock_the_same_width_for_every_entry() {
        let now = time("2026-11-16T03:00:00Z");
        let entries = [event("2026-11-16T05:02:00Z")];

        let days = by_day(&entries, now, &Utc);

        assert_eq!(days[0].entries[0].1, "05:02");
    }

    #[test]
    fn keeps_entries_of_one_day_together_in_the_order_given_so_comments_sit_under_their_day() {
        let now = time("2026-11-16T03:00:00Z");
        let entries = [
            event("2026-11-16T01:00:00Z"),
            Entry::Pending {
                ticket: 1,
                body: "sending".into(),
                at: time("2026-11-16T02:00:00Z"),
                images: Vec::new(),
            },
        ];

        let days = by_day(&entries, now, &Utc);

        assert_eq!(days.len(), 1);
        assert_eq!(days[0].entries.len(), 2);
    }
}
