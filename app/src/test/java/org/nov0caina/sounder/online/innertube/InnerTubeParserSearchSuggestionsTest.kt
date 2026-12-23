package org.nov0caina.sounder.online.innertube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineSearchSuggestionEntity

class InnerTubeParserSearchSuggestionsTest {

    @Test
    fun parseSearchSuggestions_extractsHighlightedQueriesAndFilteredMusicEntities() {
        val json = """
            {
              "contents": [
                {
                  "searchSuggestionsSectionRenderer": {
                    "contents": [
                      {
                        "searchSuggestionRenderer": {
                          "suggestion": {
                            "runs": [
                              { "text": "coldp", "bold": false },
                              { "text": "lay", "bold": true }
                            ]
                          },
                          "navigationEndpoint": {
                            "searchEndpoint": { "query": "coldplay" }
                          }
                        }
                      },
                      {
                        "searchSuggestionRenderer": {
                          "suggestion": {
                            "runs": [
                              { "text": "COLDPLAY" }
                            ]
                          },
                          "navigationEndpoint": {
                            "searchEndpoint": { "query": "COLDPLAY" }
                          }
                        }
                      },
                      {
                        "searchSuggestionRenderer": {
                          "suggestion": {
                            "runs": [
                              { "text": "coldplay ", "bold": false },
                              { "text": "yellow", "bold": true }
                            ]
                          },
                          "navigationEndpoint": {
                            "searchEndpoint": { "query": "coldplay yellow" }
                          }
                        }
                      }
                    ]
                  }
                },
                {
                  "searchSuggestionsSectionRenderer": {
                    "contents": [
                      {
                        "musicResponsiveListItemRenderer": {
                          "thumbnail": {
                            "musicThumbnailRenderer": {
                              "thumbnail": {
                                "thumbnails": [{ "url": "https://lh3.googleusercontent.com/artist=w120-h120" }]
                              }
                            }
                          },
                          "flexColumns": [
                            {
                              "musicResponsiveListItemFlexColumnRenderer": {
                                "text": { "runs": [{ "text": "Coldplay" }] }
                              }
                            },
                            {
                              "musicResponsiveListItemFlexColumnRenderer": {
                                "text": {
                                  "runs": [
                                    { "text": "Artist" },
                                    { "text": " • " },
                                    { "text": "80M monthly audience" }
                                  ]
                                }
                              }
                            }
                          ],
                          "navigationEndpoint": {
                            "browseEndpoint": {
                              "browseId": "UCDPM_n1atn2ijUwHd0NNRQw",
                              "browseEndpointContextSupportedConfigs": {
                                "browseEndpointContextMusicConfig": {
                                  "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                                }
                              }
                            }
                          }
                        }
                      },
                      {
                        "musicResponsiveListItemRenderer": {
                          "thumbnail": {
                            "musicThumbnailRenderer": {
                              "thumbnail": {
                                "thumbnails": [{ "url": "https://lh3.googleusercontent.com/song=w120-h120" }]
                              }
                            }
                          },
                          "overlay": {
                            "musicItemThumbnailOverlayRenderer": {
                              "content": {
                                "musicPlayButtonRenderer": {
                                  "playNavigationEndpoint": {
                                    "watchEndpoint": {
                                      "videoId": "yKNxeF4KMsY",
                                      "watchEndpointMusicSupportedConfigs": {
                                        "watchEndpointMusicConfig": {
                                          "musicVideoType": "MUSIC_VIDEO_TYPE_ATV"
                                        }
                                      }
                                    }
                                  }
                                }
                              }
                            }
                          },
                          "flexColumns": [
                            {
                              "musicResponsiveListItemFlexColumnRenderer": {
                                "text": { "runs": [{ "text": "Yellow" }] }
                              }
                            },
                            {
                              "musicResponsiveListItemFlexColumnRenderer": {
                                "text": {
                                  "runs": [
                                    { "text": "Song" },
                                    { "text": " • " },
                                    { "text": "Coldplay" },
                                    { "text": " • " },
                                    { "text": "Parachutes" },
                                    { "text": " • " },
                                    { "text": "4:27" }
                                  ]
                                }
                              }
                            }
                          ]
                        }
                      },
                      {
                        "musicResponsiveListItemRenderer": {
                          "thumbnail": {
                            "musicThumbnailRenderer": {
                              "thumbnail": {
                                "thumbnails": [{ "url": "https://lh3.googleusercontent.com/album=w120-h120" }]
                              }
                            }
                          },
                          "flexColumns": [
                            {
                              "musicResponsiveListItemFlexColumnRenderer": {
                                "text": { "runs": [{ "text": "Parachutes" }] }
                              }
                            },
                            {
                              "musicResponsiveListItemFlexColumnRenderer": {
                                "text": {
                                  "runs": [
                                    { "text": "Album" },
                                    { "text": " • " },
                                    {
                                      "text": "Coldplay",
                                      "navigationEndpoint": {
                                        "browseEndpoint": {
                                          "browseId": "UCDPM_n1atn2ijUwHd0NNRQw",
                                          "browseEndpointContextSupportedConfigs": {
                                            "browseEndpointContextMusicConfig": {
                                              "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                                            }
                                          }
                                        }
                                      }
                                    },
                                    { "text": " • " },
                                    { "text": "2000" }
                                  ]
                                }
                              }
                            }
                          ],
                          "navigationEndpoint": {
                            "browseEndpoint": {
                              "browseId": "MPREb_parachutes123",
                              "browseEndpointContextSupportedConfigs": {
                                "browseEndpointContextMusicConfig": {
                                  "pageType": "MUSIC_PAGE_TYPE_ALBUM"
                                }
                              }
                            }
                          }
                        }
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val result = InnerTubeParser.parseSearchSuggestions(json)

        // Queries deduplicated case-insensitively and bold runs preserved
        assertEquals(2, result.queries.size)
        assertEquals("coldplay", result.queries[0].query)
        assertEquals(2, result.queries[0].runs.size)
        assertFalse(result.queries[0].runs[0].isBold)
        assertTrue(result.queries[0].runs[1].isBold)
        assertEquals("coldplay yellow", result.queries[1].query)

        // Direct entity shortcuts: Artist, ATV Song, Album
        assertEquals(3, result.entities.size)
        val artist = result.entities[0] as OnlineSearchSuggestionEntity.Artist
        assertEquals("UCDPM_n1atn2ijUwHd0NNRQw", artist.artist.id)
        assertEquals("Coldplay", artist.artist.name)
        assertEquals("80M monthly audience", artist.artist.subtitle)

        val song = result.entities[1] as OnlineSearchSuggestionEntity.Song
        assertEquals("yKNxeF4KMsY", song.track.id)
        assertEquals("Yellow", song.track.title)
        assertEquals("Coldplay", song.track.artist)
        assertEquals("Parachutes", song.track.album)
        assertEquals(267_000L, song.track.durationMs)

        val album = result.entities[2] as OnlineSearchSuggestionEntity.Album
        assertEquals("MPREb_parachutes123", album.album.id)
        assertEquals("Parachutes", album.album.title)
        assertEquals("Coldplay", album.album.artistName)
        assertEquals("UCDPM_n1atn2ijUwHd0NNRQw", album.album.artistId)
        assertEquals("2000", album.album.year)
    }

    @Test
    fun parseSearchSuggestions_rejectsOmvVideosPodcastsPlaylistsAndSpamChannels() {
        val json = """
            {
              "contents": [
                {
                  "searchSuggestionsSectionRenderer": {
                    "contents": [
                      {
                        "musicResponsiveListItemRenderer": {
                          "overlay": {
                            "musicItemThumbnailOverlayRenderer": {
                              "content": {
                                "musicPlayButtonRenderer": {
                                  "playNavigationEndpoint": {
                                    "watchEndpoint": {
                                      "videoId": "omvVid123",
                                      "watchEndpointMusicSupportedConfigs": {
                                        "watchEndpointMusicConfig": {
                                          "musicVideoType": "MUSIC_VIDEO_TYPE_OMV"
                                        }
                                      }
                                    }
                                  }
                                }
                              }
                            }
                          },
                          "flexColumns": [
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Yellow (Official Video)" }] } } },
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Video" }, { "text": " • " }, { "text": "Coldplay" }] } } }
                          ]
                        }
                      },
                      {
                        "musicResponsiveListItemRenderer": {
                          "flexColumns": [
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Coldplay Podcast" }] } } },
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Podcast" }] } } }
                          ],
                          "navigationEndpoint": {
                            "browseEndpoint": {
                              "browseId": "MPSP_pod1",
                              "browseEndpointContextSupportedConfigs": {
                                "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE" }
                              }
                            }
                          }
                        }
                      },
                      {
                        "musicResponsiveListItemRenderer": {
                          "flexColumns": [
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Coldplay Mix" }] } } },
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Playlist" }] } } }
                          ],
                          "navigationEndpoint": {
                            "browseEndpoint": {
                              "browseId": "VLPL12345",
                              "browseEndpointContextSupportedConfigs": {
                                "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" }
                              }
                            }
                          }
                        }
                      },
                      {
                        "musicResponsiveListItemRenderer": {
                          "flexColumns": [
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Coldplay Lyrics Karaoke" }] } } },
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist" }, { "text": " • " }, { "text": "1.2K subscribers" }] } } }
                          ],
                          "navigationEndpoint": {
                            "browseEndpoint": {
                              "browseId": "UCspam123",
                              "browseEndpointContextSupportedConfigs": {
                                "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                              }
                            }
                          }
                        }
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val result = InnerTubeParser.parseSearchSuggestions(json)
        assertTrue(result.queries.isEmpty())
        assertTrue(result.entities.isEmpty())
    }

    @Test
    fun parseSearchSuggestions_malformedJsonReturnsEmptySafely() {
        assertTrue(InnerTubeParser.parseSearchSuggestions("").isEmpty)
        assertTrue(InnerTubeParser.parseSearchSuggestions("{bad json").isEmpty)
        assertTrue(InnerTubeParser.parseSearchSuggestions("{}").isEmpty)
    }
}
