package io.github.audiz.external.youtube

import io.github.audiz.external.extractYouTubeArtistId
import io.github.audiz.external.extractYouTubeBrowseId
import io.github.audiz.external.extractYouTubeVideoId
import io.github.audiz.external.isExternalMediaUrl
import io.github.audiz.external.isYouTubeAlbumBrowseId
import io.github.audiz.external.isYouTubeArtistId
import io.github.audiz.external.isYouTubeBrowseId
import io.github.audiz.external.isYouTubeTrackId
import io.ktor.client.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouTubeMusicClientTest {

    @Test
    fun parsesYouTubeMusicSearchResponse() {
        val sampleJson = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicShelfRenderer": {
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "playlistItemData": { "videoId": "dQw4w9WgXcQ" },
                                        "thumbnail": {
                                          "musicThumbnailRenderer": {
                                            "thumbnail": {
                                              "thumbnails": [
                                                { "url": "https://lh3.googleusercontent.com/abc=w60-h60-l90-rj" },
                                                { "url": "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj" }
                                              ]
                                            }
                                          }
                                        },
                                        "flexColumns": [
                                          {
                                            "musicResponsiveListItemFlexColumnRenderer": {
                                              "text": { "runs": [ { "text": "Nobody" } ] }
                                            }
                                          },
                                          {
                                            "musicResponsiveListItemFlexColumnRenderer": {
                                              "text": {
                                                "runs": [
                                                  { "text": "Песня" },
                                                  { "text": " • " },
                                                  {
                                                    "text": "Kip Shelley & Athens",
                                                    "navigationEndpoint": {
                                                      "browseEndpoint": {
                                                        "browseId": "UC123",
                                                        "browseEndpointContextSupportedData": {
                                                          "browseEndpointContextMusicConfig": {
                                                            "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                                                          }
                                                        }
                                                      }
                                                    }
                                                  },
                                                  { "text": " • " },
                                                  { "text": "3:42" }
                                                ]
                                              }
                                            }
                                          }
                                        ]
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val client = YouTubeMusicClient(getHttpClient = { HttpClient() })
        val tracks = client.parseSearchResponse(sampleJson)

        assertEquals(1, tracks.size)
        val track = tracks.first()
        assertEquals("yt:dQw4w9WgXcQ", track.id)
        assertEquals("Nobody", track.title)
        assertEquals("Kip Shelley & Athens", track.artists.first().name)
        assertEquals(222_000L, track.durationMs)
        assertEquals("https://lh3.googleusercontent.com/abc=w600-h600-l90-rj", track.coverUri)
    }

    @Test
    fun ignoresRussianCompositionLabelAndExtractsArtistAndAlbum() {
        val sampleJson = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicShelfRenderer": {
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "playlistItemData": { "videoId": "abc123XYZ00" },
                                        "flexColumns": [
                                          {
                                            "musicResponsiveListItemFlexColumnRenderer": {
                                              "text": { "runs": [ { "text": "Nobody" } ] }
                                            }
                                          },
                                          {
                                            "musicResponsiveListItemFlexColumnRenderer": {
                                              "text": {
                                                "runs": [
                                                  { "text": "Композиция" },
                                                  { "text": " • " },
                                                  { "text": "Keep Shelly in Athens" },
                                                  { "text": " • " },
                                                  { "text": "Now I'm Ready" },
                                                  { "text": " • " },
                                                  { "text": "5:21" }
                                                ]
                                              }
                                            }
                                          }
                                        ]
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val client = YouTubeMusicClient(getHttpClient = { HttpClient() })
        val track = client.parseSearchResponse(sampleJson).single()
        assertEquals("Nobody", track.title)
        assertEquals("Keep Shelly in Athens", track.artists.first().name)
        assertEquals("Now I'm Ready", track.albums.firstOrNull()?.title)
        assertEquals(321_000L, track.durationMs)
    }

    @Test
    fun parsesDurationsAndExternalIds() {
        assertEquals(222_000L, YouTubeMusicClient.parseDurationMs("3:42"))
        assertEquals(3_735_000L, YouTubeMusicClient.parseDurationMs("1:02:15"))
        assertEquals(0L, YouTubeMusicClient.parseDurationMs("invalid"))

        assertTrue(isYouTubeTrackId("yt:abc123"))
        assertFalse(isYouTubeTrackId("123456"))
        assertEquals("abc123", extractYouTubeVideoId("yt:abc123"))
        assertNull(extractYouTubeVideoId("123456"))

        assertTrue(isYouTubeArtistId("yt:artist:UC123"))
        assertEquals("UC123", extractYouTubeArtistId("yt:artist:UC123"))
        assertTrue(isYouTubeBrowseId("yt:browse:MPREb_abc"))
        assertTrue(isYouTubeAlbumBrowseId("yt:browse:MPREb_abc"))
        assertFalse(isYouTubeAlbumBrowseId("yt:browse:VLPL123"))
        assertEquals("MPREb_abc", extractYouTubeBrowseId("yt:browse:MPREb_abc"))

        assertTrue(isExternalMediaUrl("https://rr1---sn-abc.googlevideo.com/videoplayback?id=1"))
        assertTrue(isExternalMediaUrl("https://lh3.googleusercontent.com/xyz=w600-h600"))
        assertFalse(isExternalMediaUrl("https://avatars.yandex.net/get-music-content/1/2/400x400"))
    }

    @Test
    fun parsesBandSearchCatalogWithArtistAlbumsAndMergedSongs() {
        val generalJson = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicCardShelfRenderer": {
                                  "title": { "runs": [ { "text": "Linkin Park" } ] },
                                  "subtitle": { "runs": [ { "text": "Исполнитель • 202 млн слушателей в месяц" } ] },
                                  "onTap": {
                                    "browseEndpoint": {
                                      "browseId": "UCxgN32UVVztKAQd2HkXzBtw",
                                      "browseEndpointContextSupportedData": {
                                        "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                                      }
                                    }
                                  },
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "playlistItemData": { "videoId": "84J_XmGkX48" },
                                        "flexColumns": [
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Papercut" } ] } } },
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Композиция" }, { "text": " • " }, { "text": "3:05" } ] } } }
                                        ]
                                      }
                                    }
                                  ]
                                }
                              },
                              {
                                "itemSectionRenderer": {
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_k5TrR5XehBO" } },
                                        "flexColumns": [
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Hybrid Theory" } ] } } },
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Альбом • Linkin Park • 2000" } ] } } }
                                        ]
                                      }
                                    },
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "navigationEndpoint": { "browseEndpoint": { "browseId": "UCuserProfile" } },
                                        "flexColumns": [
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Fan Channel" } ] } } },
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Профиль • @fan" } ] } } }
                                        ]
                                      }
                                    },
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "playlistItemData": { "videoId": "ep1" },
                                        "flexColumns": [
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Podcast News" } ] } } },
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Выпуск • News" } ] } } }
                                        ]
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val songsJson = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicShelfRenderer": {
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "playlistItemData": { "videoId": "gB9P0kpc1O4" },
                                        "flexColumns": [
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "In the End" } ] } } },
                                          {
                                            "musicResponsiveListItemFlexColumnRenderer": {
                                              "text": {
                                                "runs": [
                                                  { "text": "Linkin Park", "navigationEndpoint": { "browseEndpoint": { "browseId": "UCxgN32UVVztKAQd2HkXzBtw" } } },
                                                  { "text": " • " },
                                                  { "text": "Papercuts", "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_123" } } },
                                                  { "text": " • " },
                                                  { "text": "3:37" }
                                                ]
                                              }
                                            }
                                          }
                                        ]
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val client = YouTubeMusicClient(getHttpClient = { HttpClient() })
        val catalog = client.parseSearchCatalog(generalJson, songsJson, "Linkin Park")

        val artists = catalog.items.filter { it.type == "artist" }.mapNotNull { it.artist }
        assertEquals(1, artists.size)
        assertEquals("yt:artist:UCxgN32UVVztKAQd2HkXzBtw", artists.single().id)
        assertEquals("Linkin Park", artists.single().name)

        val collections = catalog.items.filter { it.type == "playlist" }.mapNotNull { it.playlist }
        assertEquals(1, collections.size)
        assertEquals("yt:browse:MPREb_k5TrR5XehBO", collections.single().playlistUuid)
        assertEquals("Hybrid Theory", collections.single().title)

        val tracks = catalog.items.filter { it.type == "track" }.mapNotNull { it.track }
        assertEquals(2, tracks.size)
        assertEquals("yt:gB9P0kpc1O4", tracks[0].id)
        assertEquals("In the End", tracks[0].title)
        assertEquals("yt:84J_XmGkX48", tracks[1].id)
        assertEquals("Linkin Park", tracks[1].artists.first().name)
    }

    @Test
    fun parsesAlbumBrowseTracksWithHeaderFallback() {
        val albumJson = """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicResponsiveHeaderRenderer": {
                                  "title": { "runs": [ { "text": "Hybrid Theory" } ] },
                                  "subtitle": { "runs": [ { "text": "Альбом • 2000" } ] },
                                  "straplineTextOne": { "runs": [ { "text": "Linkin Park" } ] },
                                  "thumbnail": {
                                    "musicThumbnailRenderer": {
                                      "thumbnail": { "thumbnails": [ { "url": "https://lh3.googleusercontent.com/cover=w120-h120" } ] }
                                    }
                                  }
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ],
                  "secondaryContents": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "musicShelfRenderer": {
                            "contents": [
                              {
                                "musicResponsiveListItemRenderer": {
                                  "playlistItemData": { "videoId": "vjVkXlxsO8Q" },
                                  "flexColumns": [
                                    { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Papercut" } ] } } }
                                  ],
                                  "fixedColumns": [
                                    { "musicResponsiveListItemFixedColumnRenderer": { "text": { "runs": [ { "text": "3:05" } ] } } }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val client = YouTubeMusicClient(getHttpClient = { HttpClient() })
        val tracks = client.parseBrowseTracks(albumJson)
        assertEquals(1, tracks.size)
        val track = tracks.single()
        assertEquals("yt:vjVkXlxsO8Q", track.id)
        assertEquals("Papercut", track.title)
        assertEquals("Linkin Park", track.artists.first().name)
        assertEquals("Hybrid Theory", track.albums.firstOrNull()?.title)
        assertEquals(185_000L, track.durationMs)
        assertEquals("https://lh3.googleusercontent.com/cover=w600-h600-l90-rj", track.coverUri)
    }

    @Test
    fun parsesRadioNextTracksExcludingSeedVideo() {
        val radioJson = """
            {
              "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                  "tabbedRenderer": {
                    "watchNextTabbedResultsRenderer": {
                      "tabs": [
                        {
                          "tabRenderer": {
                            "content": {
                              "musicQueueRenderer": {
                                "content": {
                                  "playlistPanelRenderer": {
                                    "contents": [
                                      {
                                        "playlistPanelVideoRenderer": {
                                          "videoId": "seedVid1",
                                          "title": { "runs": [ { "text": "Seed Song" } ] },
                                          "longBylineText": { "runs": [ { "text": "Artist A" } ] }
                                        }
                                      },
                                      {
                                        "playlistPanelVideoRenderer": {
                                          "videoId": "recVid2",
                                          "title": { "runs": [ { "text": "Night Glow" } ] },
                                          "longBylineText": {
                                            "runs": [
                                              { "text": "Synth Artist", "navigationEndpoint": { "browseEndpoint": { "browseId": "UCxyz" } } },
                                              { "text": " • " },
                                              { "text": "Afterhours", "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_123" } } },
                                              { "text": " • " },
                                              { "text": "2023" }
                                            ]
                                          },
                                          "lengthText": { "runs": [ { "text": "4:12" } ] },
                                          "thumbnail": { "thumbnails": [ { "url": "https://lh3.googleusercontent.com/rec=w120-h120", "width": 120, "height": 120 } ] }
                                        }
                                      }
                                    ]
                                  }
                                }
                              }
                            }
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val client = YouTubeMusicClient(getHttpClient = { HttpClient() })
        val tracks = client.parseRadioResponse(radioJson, seedVideoId = "seedVid1", limit = 20)
        assertEquals(1, tracks.size)
        val rec = tracks.single()
        assertEquals("yt:recVid2", rec.id)
        assertEquals("Night Glow", rec.title)
        assertEquals("Synth Artist", rec.artists.first().name)
        assertEquals("Afterhours", rec.albums.firstOrNull()?.title)
        assertEquals(252_000L, rec.durationMs)
        assertEquals("https://lh3.googleusercontent.com/rec=w600-h600-l90-rj", rec.coverUri)
    }

    @Test
    fun radioParserIgnoresLikeCountLabelsAsAlbumTitle() {
        val radioJson = """
            {
              "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                  "tabbedRenderer": {
                    "watchNextTabbedResultsRenderer": {
                      "tabs": [
                        {
                          "tabRenderer": {
                            "content": {
                              "musicQueueRenderer": {
                                "content": {
                                  "playlistPanelRenderer": {
                                    "contents": [
                                      {
                                        "playlistPanelVideoRenderer": {
                                          "videoId": "recVidLike1",
                                          "title": { "runs": [ { "text": "Every You Every Me" } ] },
                                          "longBylineText": {
                                            "runs": [
                                              { "text": "Placebo", "navigationEndpoint": { "browseEndpoint": { "browseId": "UCp1" } } },
                                              { "text": " • " },
                                              { "text": "365K likes" }
                                            ]
                                          },
                                          "lengthText": { "runs": [ { "text": "3:36" } ] }
                                        }
                                      },
                                      {
                                        "playlistPanelVideoRenderer": {
                                          "videoId": "recVidLike2",
                                          "title": { "runs": [ { "text": "Don't Speak" } ] },
                                          "longBylineText": {
                                            "runs": [
                                              { "text": "No Doubt", "navigationEndpoint": { "browseEndpoint": { "browseId": "UCp2" } } },
                                              { "text": " • " },
                                              { "text": "Отметок \"Нравится\": 4,8 млн" }
                                            ]
                                          },
                                          "lengthText": { "runs": [ { "text": "5:01" } ] }
                                        }
                                      }
                                    ]
                                  }
                                }
                              }
                            }
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val client = YouTubeMusicClient(getHttpClient = { HttpClient() })
        val tracks = client.parseRadioResponse(radioJson, limit = 10)
        assertEquals(2, tracks.size)
        assertTrue(tracks[0].albums.isEmpty(), "Like count must not be parsed as album title: ${tracks[0].albums}")
        assertTrue(tracks[1].albums.isEmpty(), "Russian like count must not be parsed as album title: ${tracks[1].albums}")
    }

    @Test
    fun parsesWebYoutubeNextRadioSimpleTextAndStripsTopicSuffix() {
        val webNextJson = """
            {
              "contents": {
                "twoColumnWatchNextResults": {
                  "playlist": {
                    "playlist": {
                      "contents": [
                        {
                          "playlistPanelVideoRenderer": {
                            "videoId": "V0XpV4Y0TJk",
                            "title": { "simpleText": "Ave Maris stella" },
                            "longBylineText": {
                              "runs": [
                                { "text": "Schola Gregoriana Mediolanensis - Topic", "navigationEndpoint": { "browseEndpoint": { "browseId": "UCSbVehls" } } }
                              ]
                            },
                            "lengthText": { "simpleText": "3:42" }
                          }
                        },
                        {
                          "playlistPanelVideoRenderer": {
                            "videoId": "soiYoR_dj8E",
                            "title": { "simpleText": "Homo quidam" },
                            "longBylineText": {
                              "runs": [
                                { "text": "Schola Gregoriana Mediolanensis - Topic", "navigationEndpoint": { "browseEndpoint": { "browseId": "UCSbVehls" } } }
                              ]
                            },
                            "lengthText": { "simpleText": "3:26" }
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val client = YouTubeMusicClient(getHttpClient = { HttpClient() })
        val tracks = client.parseRadioResponse(webNextJson, seedVideoId = "V0XpV4Y0TJk", limit = 10)

        assertEquals(1, tracks.size)
        val track = tracks.first()
        assertEquals("yt:soiYoR_dj8E", track.id)
        assertEquals("Homo quidam", track.title)
        assertEquals("Schola Gregoriana Mediolanensis", track.artists.first().name)
        assertEquals(206_000L, track.durationMs)
    }
}
