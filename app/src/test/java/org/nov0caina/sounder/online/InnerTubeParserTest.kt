package org.nov0caina.sounder.online

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.innertube.InnerTubeParser
import org.nov0caina.sounder.online.model.AudioQuality
import org.nov0caina.sounder.online.model.OnlineTrack

class InnerTubeParserTest {

    @Test
    fun testParseDuration() {
        assertEquals(202000L, InnerTubeParser.parseDuration("3:22"))
        assertEquals(45000L, InnerTubeParser.parseDuration("0:45"))
        assertEquals(3910000L, InnerTubeParser.parseDuration("1:05:10"))
        assertEquals(0L, InnerTubeParser.parseDuration(""))
        assertEquals(0L, InnerTubeParser.parseDuration("invalid"))
    }

    @Test
    fun testUpgradeArtworkResolution() {
        val original = "https://yt3.googleusercontent.com/test=w120-h120-l90-rj"
        val upgraded = InnerTubeParser.upgradeArtworkResolution(original)
        assertEquals("https://yt3.googleusercontent.com/test=w544-h544-l90-rj", upgraded)
    }

    @Test
    fun testParseSearchResults() {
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
                                    "playlistItemData": {
                                      "videoId": "test_video_123"
                                    },
                                    "doubleTapCommand": {
                                      "watchEndpoint": {
                                        "videoId": "test_video_123",
                                        "watchEndpointMusicSupportedConfigs": {
                                          "watchEndpointMusicConfig": {
                                            "musicVideoType": "MUSIC_VIDEO_TYPE_ATV"
                                          }
                                        }
                                      }
                                    },
                                    "flexColumns": [
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": {
                                            "runs": [
                                              { "text": "Blinding Lights" }
                                            ]
                                          }
                                        }
                                      },
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": {
                                            "runs": [
                                              { "text": "The Weeknd" },
                                              { "text": " • " },
                                              { "text": "After Hours" },
                                              { "text": " • " },
                                              { "text": "3:20" }
                                            ]
                                          }
                                        }
                                      }
                                    ],
                                    "thumbnail": {
                                      "musicThumbnailRenderer": {
                                        "thumbnail": {
                                          "thumbnails": [
                                            { "url": "https://lh3.googleusercontent.com/test=w120-h120-l90-rj" }
                                          ]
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
                    }
                  }
                }
              ]
            }
          }
        }
        """.trimIndent()

        val results = InnerTubeParser.parseSearchResults(sampleJson)
        assertEquals(1, results.size)

        val track = results[0]
        assertEquals("test_video_123", track.id)
        assertEquals("Blinding Lights", track.title)
        assertEquals("The Weeknd", track.artist)
        assertEquals("After Hours", track.album)
        assertEquals(200000L, track.durationMs)
        assertNotNull(track.artworkUrl)
    }

    @Test
    fun testParseMultiCategorySearch() {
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
                            "musicCardShelfRenderer": {
                              "title": {
                                "runs": [
                                  {
                                    "text": "Rammstein",
                                    "navigationEndpoint": {
                                      "browseEndpoint": {
                                        "browseId": "UCs6GGpd9zvsYghuYe0VDFUQ",
                                        "browseEndpointContextSupportedConfigs": {
                                          "browseEndpointContextMusicConfig": {
                                            "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                                          }
                                        }
                                      }
                                    }
                                  }
                                ]
                              },
                              "subtitle": {
                                "runs": [
                                  { "text": "Artist" },
                                  { "text": " • " },
                                  { "text": "45.9M monthly audience" }
                                ]
                              },
                              "thumbnail": {
                                "musicThumbnailRenderer": {
                                  "thumbnail": {
                                    "thumbnails": [
                                      { "url": "https://lh3.googleusercontent.com/avatar=w120-h120" }
                                    ]
                                  }
                                }
                              }
                            }
                          },
                          {
                            "itemSectionRenderer": {
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "vid_du_hast" },
                                    "flexColumns": [
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": { "runs": [{ "text": "Du hast" }] }
                                        }
                                      },
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": {
                                            "runs": [
                                              { "text": "Song" },
                                              { "text": " • " },
                                              { "text": "Rammstein" },
                                              { "text": " • " },
                                              { "text": "Sehnsucht" },
                                              { "text": " • " },
                                              { "text": "3:54" }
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

        val result = InnerTubeParser.parseMultiCategorySearch(sampleJson)
        assertEquals(1, result.artists.size)
        assertEquals("UCs6GGpd9zvsYghuYe0VDFUQ", result.artists[0].id)
        assertEquals("Rammstein", result.artists[0].name)
        assertEquals("45.9M monthly audience", result.artists[0].subtitle)

        assertEquals(1, result.tracks.size)
        assertEquals("vid_du_hast", result.tracks[0].id)
        assertEquals("Du hast", result.tracks[0].title)
        assertEquals(234000L, result.tracks[0].durationMs)
    }

    @Test
    fun testTrackItemsDoNotGeneratePhantomArtistsWithoutAvatars() {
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
                            "itemSectionRenderer": {
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "track_123" },
                                    "flexColumns": [
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": { "runs": [{ "text": "Song Name" }] }
                                        }
                                      },
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": {
                                            "runs": [
                                              { "text": "Song" },
                                              { "text": " • " },
                                              {
                                                "text": "Song Artist",
                                                "navigationEndpoint": {
                                                  "browseEndpoint": {
                                                    "browseId": "UCartist123",
                                                    "browseEndpointContextSupportedConfigs": {
                                                      "browseEndpointContextMusicConfig": {
                                                        "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                                                      }
                                                    }
                                                  }
                                                }
                                              }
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

        val result = InnerTubeParser.parseMultiCategorySearch(sampleJson)
        assertEquals(1, result.tracks.size)
        assertTrue("Artists list should not contain phantom artists extracted from song items", result.artists.isEmpty())
    }

    @Test
    fun testParseArtistDetail() {
        val sampleJson = """
        {
          "header": {
            "musicImmersiveHeaderRenderer": {
              "title": { "runs": [{ "text": "Rammstein" }] },
              "description": { "runs": [{ "text": "Legendary German Neue Deutsche Härte band." }] },
              "thumbnail": {
                "musicThumbnailRenderer": {
                  "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/hero=w120-h120" }] }
                }
              }
            }
          },
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [
                {
                  "tabRenderer": {
                    "content": {
                      "sectionListRenderer": {
                        "contents": [
                          {
                            "musicShelfRenderer": {
                              "title": { "runs": [{ "text": "Top songs" }] },
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "top_vid_1" },
                                    "doubleTapCommand": {
                                      "watchEndpoint": {
                                        "videoId": "top_vid_1",
                                        "watchEndpointMusicSupportedConfigs": {
                                          "watchEndpointMusicConfig": {
                                            "musicVideoType": "MUSIC_VIDEO_TYPE_ATV"
                                          }
                                        }
                                      }
                                    },
                                    "flexColumns": [
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": { "runs": [{ "text": "Sonne" }] }
                                        }
                                      },
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": { "runs": [{ "text": "Rammstein" }, { "text": " • " }, { "text": "4:32" }] }
                                        }
                                      }
                                    ]
                                  }
                                }
                              ]
                            }
                          },
                          {
                            "musicCarouselShelfRenderer": {
                              "header": {
                                "musicCarouselShelfBasicHeaderRenderer": {
                                  "title": { "runs": [{ "text": "Albums" }] }
                                }
                              },
                              "contents": [
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Zeit" }] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "MPREb_zeit_album" }
                                    },
                                    "subtitle": { "runs": [{ "text": "2022" }] },
                                    "thumbnailRenderer": {
                                      "musicThumbnailRenderer": {
                                        "thumbnail": { "thumbnails": [{ "url": "https://yt3.googleusercontent.com/zeit=w120-h120" }] }
                                      }
                                    }
                                  }
                                }
                              ]
                            }
                          },
                          {
                            "musicCarouselShelfRenderer": {
                              "header": {
                                "musicCarouselShelfBasicHeaderRenderer": {
                                  "title": { "runs": [{ "text": "Fans might also like" }] }
                                }
                              },
                              "contents": [
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Eisbrecher" }] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "UC_eisbrecher" }
                                    },
                                    "subtitle": { "runs": [{ "text": "1.2M subscribers" }] }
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

        val detail = InnerTubeParser.parseArtistDetail("UCs6GGpd9zvsYghuYe0VDFUQ", sampleJson)
        assertEquals("Rammstein", detail.name)
        assertEquals("Legendary German Neue Deutsche Härte band.", detail.description)
        assertEquals(1, detail.topSongs.size)
        assertEquals("Sonne", detail.topSongs[0].title)
        assertEquals(1, detail.albums.size)
        assertEquals("Zeit", detail.albums[0].title)
        assertEquals("2022", detail.albums[0].year)
        assertEquals(1, detail.relatedArtists.size)
        assertEquals("Eisbrecher", detail.relatedArtists[0].name)
    }

    @Test
    fun testParseArtistDetailPrefersMonthlyListenerCount() {
        val sampleJson = """
        {
          "header": {
            "musicImmersiveHeaderRenderer": {
              "title": { "runs": [{ "text": "Korn" }] },
              "subscriptionButton": {
                "subscribeButtonRenderer": {
                  "subscriberCountText": { "runs": [{ "text": "3.81M" }] },
                  "longSubscriberCountText": { "runs": [{ "text": "3.81M subscribers" }] }
                }
              },
              "monthlyListenerCount": {
                "runs": [{ "text": "16.9M monthly audience" }]
              }
            }
          }
        }
        """.trimIndent()

        val detail = InnerTubeParser.parseArtistDetail("UCdSgOgQ0WtelXBMKF3tDsqg", sampleJson)
        assertEquals("Korn", detail.name)
        assertEquals("16.9M monthly audience", detail.subscribers)
    }

    @Test
    fun testCleanArtistDescription() {
        val raw = "AC/DC are an Australian rock band formed in Sydney in 1973.\n\nFrom Wikipedia (https://en.wikipedia.org/wiki/AC/DC) under Creative Commons"
        val cleaned = InnerTubeParser.cleanArtistDescription(raw)
        assertEquals("AC/DC are an Australian rock band formed in Sydney in 1973.", cleaned)
    }

    @Test
    fun testParseAlbumDetail() {
        val sampleJson = """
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
                              "title": { "runs": [{ "text": "Zeit" }] },
                              "straplineTextOne": { "runs": [{ "text": "Rammstein" }] },
                              "subtitle": { "runs": [{ "text": "Album" }, { "text": " • " }, { "text": "2022" }] },
                              "thumbnail": {
                                "musicThumbnailRenderer": {
                                  "thumbnail": { "thumbnails": [{ "url": "https://yt3.googleusercontent.com/cover=w120-h120" }] }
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
                              "playlistItemData": { "videoId": "track_zeit_1" },
                              "flexColumns": [
                                {
                                  "musicResponsiveListItemFlexColumnRenderer": {
                                    "text": { "runs": [{ "text": "Armee der Tristen" }] }
                                  }
                                }
                              ],
                              "fixedColumns": [
                                {
                                  "musicResponsiveListItemFixedColumnRenderer": {
                                    "text": { "runs": [{ "text": "3:26" }] }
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
        }
        """.trimIndent()

        val album = InnerTubeParser.parseAlbumDetail("MPREb_zeit_album", sampleJson)
        assertEquals("Zeit", album.title)
        assertEquals("Rammstein", album.artist)
        assertEquals("2022", album.year)
        assertEquals(1, album.tracks.size)
        assertEquals("Armee der Tristen", album.tracks[0].title)
        assertEquals("track_zeit_1", album.tracks[0].id)
        assertEquals(206000L, album.tracks[0].durationMs)
    }

    @Test
    fun testParseAlbumDetailExtractsArtistIdFromStraplineAndSubtitleFallback() {
        val straplineJson = """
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
                              "title": { "runs": [{ "text": "Lateralus" }] },
                              "straplineTextOne": {
                                "runs": [
                                  {
                                    "text": "TOOL",
                                    "navigationEndpoint": {
                                      "browseEndpoint": {
                                        "browseId": "UC_TOOL_ARTIST"
                                      }
                                    }
                                  }
                                ]
                              },
                              "subtitle": { "runs": [{ "text": "Album • 2001" }] }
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
        val straplineAlbum = InnerTubeParser.parseAlbumDetail("MPREb_lateralus", straplineJson)
        assertEquals("UC_TOOL_ARTIST", straplineAlbum.artistId)
        assertEquals("TOOL", straplineAlbum.artist)

        val subtitleFallbackJson = """
        {
          "header": {
            "musicDetailHeaderRenderer": {
              "title": { "runs": [{ "text": "Meds" }] },
              "subtitle": {
                "runs": [
                  { "text": "Album" },
                  { "text": " • " },
                  {
                    "text": "Placebo",
                    "navigationEndpoint": {
                      "browseEndpoint": {
                        "browseId": "MPLA_custom_artist_id",
                        "browseEndpointContextSupportedConfigs": {
                          "browseEndpointContextMusicConfig": {
                            "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                          }
                        }
                      }
                    }
                  },
                  { "text": " • " },
                  { "text": "2006" }
                ]
              }
            }
          }
        }
        """.trimIndent()
        val subtitleAlbum = InnerTubeParser.parseAlbumDetail("MPREb_meds", subtitleFallbackJson)
        assertEquals("MPLA_custom_artist_id", subtitleAlbum.artistId)
        assertEquals("Placebo", subtitleAlbum.artist)
        assertEquals("2006", subtitleAlbum.year)
    }

    @Test
    fun testParseStreamUrl() {
        val playerJson = """
        {
          "streamingData": {
            "adaptiveFormats": [
              {
                "itag": 249,
                "mimeType": "audio/webm; codecs=\"opus\"",
                "bitrate": 50000,
                "url": "https://stream.audio/low"
              },
              {
                "itag": 251,
                "mimeType": "audio/webm; codecs=\"opus\"",
                "bitrate": 160000,
                "url": "https://stream.audio/high"
              }
            ]
          }
        }
        """.trimIndent()

        val highUrl = InnerTubeParser.parseStreamUrl(playerJson, AudioQuality.HIGH_QUALITY)
        assertEquals("https://stream.audio/high", highUrl)

        val dataSaverUrl = InnerTubeParser.parseStreamUrl(playerJson, AudioQuality.DATA_SAVER)
        assertEquals("https://stream.audio/low", dataSaverUrl)

        val progressiveJson = """
        {
          "streamingData": {
            "formats": [
              {
                "itag": 18,
                "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                "bitrate": 381467,
                "url": "https://stream.progressive/itag18"
              }
            ]
          }
        }
        """.trimIndent()
        val fallbackUrl = InnerTubeParser.parseStreamUrl(progressiveJson, AudioQuality.HIGH_QUALITY)
        assertEquals("https://stream.progressive/itag18", fallbackUrl)
    }

    @Test
    fun testStrictAtvTrackClassificationAndVideoRejection() {
        // 1. Studio track with MUSIC_VIDEO_TYPE_ATV
        val atvJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "studio_1" },
          "doubleTapCommand": {
            "watchEndpoint": {
              "videoId": "studio_1",
              "watchEndpointMusicSupportedConfigs": {
                "watchEndpointMusicConfig": {
                  "musicVideoType": "MUSIC_VIDEO_TYPE_ATV"
                }
              }
            }
          },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Thunderstruck" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "AC/DC" }, { "text": " • " }, { "text": "4:52" }] }
              }
            }
          ]
        }
        """.trimIndent())
        val atvTrack = InnerTubeParser.parseTrackItem(atvJson)
        assertNotNull(atvTrack)
        assertTrue(atvTrack!!.isStudioTrack)

        // 2. ATV type found via menu item watchEndpoint
        val menuAtvJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "menu_atv_1" },
          "menu": {
            "menuRenderer": {
              "items": [
                {
                  "menuNavigationItemRenderer": {
                    "navigationEndpoint": {
                      "watchEndpoint": {
                        "videoId": "menu_atv_1",
                        "watchEndpointMusicSupportedConfigs": {
                          "watchEndpointMusicConfig": {
                            "musicVideoType": "MUSIC_VIDEO_TYPE_ATV"
                          }
                        }
                      }
                    }
                  }
                }
              ]
            }
          },
          "flexColumns": [
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Back In Black" }] } } },
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "AC/DC" }] } } }
          ]
        }
        """.trimIndent())
        assertNotNull(InnerTubeParser.parseTrackItem(menuAtvJson))

        // 3. Video track with MUSIC_VIDEO_TYPE_OMV is strictly rejected (even in songs-only context)
        val omvJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "video_1" },
          "doubleTapCommand": {
            "watchEndpoint": {
              "videoId": "video_1",
              "watchEndpointMusicSupportedConfigs": {
                "watchEndpointMusicConfig": {
                  "musicVideoType": "MUSIC_VIDEO_TYPE_OMV"
                }
              }
            }
          },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Thunderstruck (Official Video)" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "AC/DC" }, { "text": " • " }, { "text": "4:52" }] }
              }
            }
          ]
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(omvJson))
        assertNull(InnerTubeParser.parseTrackItem(omvJson, isSongsOnlyContext = true))

        // 4. UGC track with MUSIC_VIDEO_TYPE_UGC is strictly rejected
        val ugcJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "ugc_1" },
          "overlay": {
            "musicItemThumbnailOverlayRenderer": {
              "content": {
                "musicPlayButtonRenderer": {
                  "playNavigationEndpoint": {
                    "watchEndpoint": {
                      "videoId": "ugc_1",
                      "watchEndpointMusicSupportedConfigs": {
                        "watchEndpointMusicConfig": {
                          "musicVideoType": "MUSIC_VIDEO_TYPE_UGC"
                        }
                      }
                    }
                  }
                }
              }
            }
          },
          "flexColumns": [
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Live Cover" }] } } },
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Fan Channel" }] } } }
          ]
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(ugcJson))

        // 5. Track with "Canción" run badge and square thumbnail accepted
        val badgeSongJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "badge_song" },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Down with the Sickness" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Canción" }, { "text": " • " }, { "text": "Disturbed" }] }
              }
            }
          ]
        }
        """.trimIndent())
        val badgeSongTrack = InnerTubeParser.parseTrackItem(badgeSongJson)
        assertNotNull(badgeSongTrack)
        assertTrue(badgeSongTrack!!.isStudioTrack)

        // 6. Track with "Vídeo" run badge is strictly rejected
        val badgeVideoJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "badge_video" },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Down with the Sickness Live" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Vídeo" }, { "text": " • " }, { "text": "Disturbed" }] }
              }
            }
          ]
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(badgeVideoJson))

        // 7. Untyped track with widescreen ytimg thumbnail or video title marker is rejected
        val widescreenUntypedJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "ytimg_untyped" },
          "flexColumns": [
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Some Song" }] } } },
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist" }] } } }
          ],
          "thumbnail": {
            "musicThumbnailRenderer": {
              "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/abc/hqdefault.jpg", "width": 480, "height": 360 }] }
            }
          }
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(widescreenUntypedJson))
        assertNull(InnerTubeParser.parseTrackItem(widescreenUntypedJson, isSongsOnlyContext = true))

        val lyricVideoTitleJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "lyric_video_untyped" },
          "flexColumns": [
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Song (Lyric Video)" }] } } },
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist" }] } } }
          ]
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(lyricVideoTitleJson, isSongsOnlyContext = true))

        // 8. Fail-closed: untyped item with zero positive ATV context is rejected outside PARAMS_SONGS
        val ambiguousUntypedJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "ambiguous_1" },
          "flexColumns": [
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Mystery Track" }] } } },
            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Mystery Artist" }] } } }
          ]
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(ambiguousUntypedJson, isSongsOnlyContext = false))
        assertNotNull(InnerTubeParser.parseTrackItem(ambiguousUntypedJson, isSongsOnlyContext = true))
    }

    @Test
    fun testVideoShelvesExcludedFromSearchHomeArtistAndAlbum() {
        val searchWithVideoShelf = """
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
                              "title": { "runs": [{ "text": "Videos" }] },
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "vid_shelf_1" },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Some Clip" }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Song" }, { "text": " • " }, { "text": "Band" }] } } }
                                    ]
                                  }
                                }
                              ]
                            }
                          },
                          {
                            "musicShelfRenderer": {
                              "title": { "runs": [{ "text": "Songs" }] },
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "atv_song_1" },
                                    "doubleTapCommand": {
                                      "watchEndpoint": {
                                        "watchEndpointMusicSupportedConfigs": {
                                          "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" }
                                        }
                                      }
                                    },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Clean Audio" }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Band" }] } } }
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
        val searchRes = InnerTubeParser.parseMultiCategorySearch(searchWithVideoShelf)
        assertEquals(listOf("atv_song_1"), searchRes.tracks.map { it.id })

        val homeJson = """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [
                {
                  "tabRenderer": {
                    "content": {
                      "sectionListRenderer": {
                        "contents": [
                          {
                            "musicCarouselShelfRenderer": {
                              "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Top music videos" }] } } },
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "home_omv" },
                                    "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Video Hit" }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Pop Star" }] } } }
                                    ]
                                  }
                                }
                              ]
                            }
                          },
                          {
                            "musicCarouselShelfRenderer": {
                              "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Quick picks" }] } } },
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "home_atv" },
                                    "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } } } },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Audio Hit" }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Pop Star" }] } } }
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
        val chartsJson = """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [
                {
                  "tabRenderer": {
                    "content": {
                      "sectionListRenderer": {
                        "contents": [
                          {
                            "musicCarouselShelfRenderer": {
                              "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Videos musicales" }] } } },
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "chart_omv" },
                                    "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Chart Video" }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Star" }] } } }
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
        val feed = InnerTubeParser.parseHomeFeed(homeJson, null, chartsJson)
        assertEquals(listOf("home_atv"), feed.quickPicks.map { it.id })
        assertEquals(listOf("home_atv"), feed.trendingTracks.map { it.id })

        val artistJson = """
        {
          "header": { "musicImmersiveHeaderRenderer": { "title": { "runs": [{ "text": "Pop Star" }] } } },
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [
                {
                  "tabRenderer": {
                    "content": {
                      "sectionListRenderer": {
                        "contents": [
                          {
                            "musicShelfRenderer": {
                              "title": { "runs": [{ "text": "Top songs" }] },
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "artist_omv" },
                                    "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Intro Video" }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Pop Star" }] } } }
                                    ]
                                  }
                                },
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "artist_atv" },
                                    "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } } } },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Studio Hit" }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Pop Star" }] } } }
                                    ]
                                  }
                                }
                              ]
                            }
                          },
                          {
                            "musicShelfRenderer": {
                              "title": { "runs": [{ "text": "Videos" }] },
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "artist_vid_shelf" },
                                    "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } } } },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Video Shelf Track" }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Pop Star" }] } } }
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
        val artistDetail = InnerTubeParser.parseArtistDetail("UC_pop", artistJson)
        assertEquals(listOf("artist_atv"), artistDetail.topSongs.map { it.id })

        val visualAlbumJson = """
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
                              "title": { "runs": [{ "text": "Visual Deluxe" }] },
                              "straplineTextOne": { "runs": [{ "text": "Pop Star" }] },
                              "subtitle": { "runs": [{ "text": "Album • 2024" }] }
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
                              "playlistItemData": { "videoId": "alb_atv_1" },
                              "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } } } },
                              "flexColumns": [
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Track One" }] } } }
                              ]
                            }
                          },
                          {
                            "musicResponsiveListItemRenderer": {
                              "playlistItemData": { "videoId": "alb_omv_bonus" },
                              "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } },
                              "flexColumns": [
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Track One (Music Video)" }] } } }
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
        val albumDetail = InnerTubeParser.parseAlbumDetail("MPREb_visual", visualAlbumJson)
        assertEquals(listOf("alb_atv_1"), albumDetail.tracks.map { it.id })
    }

    @Test
    fun testPodcastEpisodeAndNonMusicTrackRejection() {
        // 1. Episode via pageType MUSIC_PAGE_TYPE_PODCAST_EPISODE
        val episodePageTypeJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "ep_vid_1" },
          "navigationEndpoint": {
            "browseEndpoint": {
              "browseId": "MPED_123",
              "browseEndpointContextSupportedConfigs": {
                "browseEndpointContextMusicConfig": {
                  "pageType": "MUSIC_PAGE_TYPE_PODCAST_EPISODE"
                }
              }
            }
          },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Episode 42: Deep Tech Talks" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Tech Channel" }, { "text": " • " }, { "text": "45:00" }] }
              }
            }
          ]
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(episodePageTypeJson))

        // 2. Non-music track via MUSIC_PAGE_TYPE_NON_MUSIC_AUDIO_TRACK_PAGE
        val nonMusicAudioJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "non_music_vid" },
          "navigationEndpoint": {
            "browseEndpoint": {
              "browseId": "audiobook_track",
              "browseEndpointContextSupportedConfigs": {
                "browseEndpointContextMusicConfig": {
                  "pageType": "MUSIC_PAGE_TYPE_NON_MUSIC_AUDIO_TRACK_PAGE"
                }
              }
            }
          },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Chapter 1: The Beginning" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Narrator Guy" }, { "text": " • " }, { "text": "12:30" }] }
              }
            }
          ]
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(nonMusicAudioJson))

        // 3. Episode via "Episode" text badge run in subtitle
        val episodeBadgeRunJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "ep_run_vid" },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Cave Art Secrets" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Episode" }, { "text": " • " }, { "text": "Ancient Origins" }] }
              }
            }
          ]
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(episodeBadgeRunJson))

        // 4. Episode via "Episodio" Spanish text badge
        val episodioBadgeRunJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "ep_es_vid" },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Misterios del Universo" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Episodio" }, { "text": " • " }, { "text": "Ciencia Hoy" }] }
              }
            }
          ]
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(episodioBadgeRunJson))

        // 5. Podcast via inline badge accessibility data
        val podcastBadgeJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "podcast_badge_vid" },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Daily News Digest" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Global News" }] }
              }
            }
          ],
          "badges": [
            {
              "musicInlineBadgeRenderer": {
                "accessibilityData": "Podcast episode"
              }
            }
          ]
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(podcastBadgeJson))

        // 6. Podcast show browseId in artist or album navigation
        val podcastShowNavJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "podcast_show_vid" },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Interviews with Scientists" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": {
                  "runs": [
                    {
                      "text": "Science Show",
                      "navigationEndpoint": {
                        "browseEndpoint": {
                          "browseId": "MPSP_science_show_123",
                          "browseEndpointContextSupportedConfigs": {
                            "browseEndpointContextMusicConfig": {
                              "pageType": "MUSIC_PAGE_TYPE_PODCAST_SHOW"
                            }
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
          ]
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(podcastShowNavJson))
    }

    @Test
    fun testUserChannelAndPodcastShowRejectionFromSearch() {
        val searchJson = JSONObject("""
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
                              "title": {
                                "runs": [
                                  {
                                    "text": "Gaming Creator Daily",
                                    "navigationEndpoint": {
                                      "browseEndpoint": {
                                        "browseId": "UC_gamer_channel_xyz",
                                        "browseEndpointContextSupportedConfigs": {
                                          "browseEndpointContextMusicConfig": {
                                            "pageType": "MUSIC_PAGE_TYPE_USER_CHANNEL"
                                          }
                                        }
                                      }
                                    }
                                  }
                                ]
                              },
                              "subtitle": {
                                "runs": [{ "text": "Channel" }, { "text": " • " }, { "text": "2M subscribers" }]
                              }
                            }
                          },
                          {
                            "musicShelfRenderer": {
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "navigationEndpoint": {
                                      "browseEndpoint": {
                                        "browseId": "UC_vlogger_profile",
                                        "browseEndpointContextSupportedConfigs": {
                                          "browseEndpointContextMusicConfig": {
                                            "pageType": "MUSIC_PAGE_TYPE_USER_PROFILE"
                                          }
                                        }
                                      }
                                    },
                                    "flexColumns": [
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": { "runs": [{ "text": "Vlogger Guy" }] }
                                        }
                                      },
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": { "runs": [{ "text": "Profile" }] }
                                        }
                                      }
                                    ]
                                  }
                                },
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "legit_metal_song" },
                                    "doubleTapCommand": {
                                      "watchEndpoint": {
                                        "watchEndpointMusicSupportedConfigs": {
                                          "watchEndpointMusicConfig": {
                                            "musicVideoType": "MUSIC_VIDEO_TYPE_ATV"
                                          }
                                        }
                                      }
                                    },
                                    "flexColumns": [
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": { "runs": [{ "text": "Holy Wars" }] }
                                        }
                                      },
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": {
                                            "runs": [
                                              {
                                                "text": "Megadeth",
                                                "navigationEndpoint": {
                                                  "browseEndpoint": {
                                                    "browseId": "UC_megadeth_id",
                                                    "browseEndpointContextSupportedConfigs": {
                                                      "browseEndpointContextMusicConfig": {
                                                        "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                                                      }
                                                    }
                                                  }
                                                }
                                              },
                                              { "text": " • " },
                                              { "text": "Rust in Peace" }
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
        """.trimIndent())

        val result = InnerTubeParser.parseMultiCategorySearch(searchJson.toString())

        // Non-music user channel and profile MUST NOT be added to artists
        assertTrue(result.artists.none { it.id == "UC_gamer_channel_xyz" })
        assertTrue(result.artists.none { it.id == "UC_vlogger_profile" })

        // Neither user channel nor user profile should leak into tracks
        assertEquals(1, result.tracks.size)
        assertEquals("legit_metal_song", result.tracks[0].id)
        assertEquals("Holy Wars", result.tracks[0].title)
        assertEquals("Megadeth", result.tracks[0].artist)
    }

    @Test
    fun testLegitimateSongWithEpisodeOrShowInTitlePreserved() {
        val songWithEpisodeInTitle = JSONObject("""
        {
          "playlistItemData": { "videoId": "dr_dre_ep_1" },
          "doubleTapCommand": {
            "watchEndpoint": {
              "watchEndpointMusicSupportedConfigs": {
                "watchEndpointMusicConfig": {
                  "musicVideoType": "MUSIC_VIDEO_TYPE_ATV"
                }
              }
            }
          },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Episode 1" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": {
                  "runs": [
                    {
                      "text": "Dr. Dre",
                      "navigationEndpoint": {
                        "browseEndpoint": {
                          "browseId": "UC_dr_dre_id",
                          "browseEndpointContextSupportedConfigs": {
                            "browseEndpointContextMusicConfig": {
                              "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                            }
                          }
                        }
                      }
                    },
                    { "text": " • " },
                    {
                      "text": "2001",
                      "navigationEndpoint": {
                        "browseEndpoint": {
                          "browseId": "MPRE_2001_album",
                          "browseEndpointContextSupportedConfigs": {
                            "browseEndpointContextMusicConfig": {
                              "pageType": "MUSIC_PAGE_TYPE_ALBUM"
                            }
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
          ]
        }
        """.trimIndent())

        val track = InnerTubeParser.parseTrackItem(songWithEpisodeInTitle)
        assertNotNull(track)
        assertEquals("dr_dre_ep_1", track!!.id)
        assertEquals("Episode 1", track.title)
        assertEquals("Dr. Dre", track.artist)
        assertEquals("2001", track.album)
        assertTrue(track.isStudioTrack)

        val songWithShowInTitle = JSONObject("""
        {
          "playlistItemData": { "videoId": "queen_show_vid" },
          "doubleTapCommand": {
            "watchEndpoint": {
              "watchEndpointMusicSupportedConfigs": {
                "watchEndpointMusicConfig": {
                  "musicVideoType": "MUSIC_VIDEO_TYPE_ATV"
                }
              }
            }
          },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "The Show Must Go On" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": {
                  "runs": [
                    {
                      "text": "Queen",
                      "navigationEndpoint": {
                        "browseEndpoint": {
                          "browseId": "UC_queen_id",
                          "browseEndpointContextSupportedConfigs": {
                            "browseEndpointContextMusicConfig": {
                              "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                            }
                          }
                        }
                      }
                    },
                    { "text": " • " },
                    { "text": "Innuendo" }
                  ]
                }
              }
            }
          ]
        }
        """.trimIndent())

        val trackQueen = InnerTubeParser.parseTrackItem(songWithShowInTitle)
        assertNotNull(trackQueen)
        assertEquals("queen_show_vid", trackQueen!!.id)
        assertEquals("The Show Must Go On", trackQueen.title)
        assertEquals("Queen", trackQueen.artist)
        assertTrue(trackQueen.isStudioTrack)
    }

    @Test
    fun testAlbumDisambiguationRejectsPodcastShow() {
        val albumDetail = InnerTubeParser.parseAlbumDetail("MPSP_podcast_show_123", "{}")
        assertEquals(0, albumDetail.tracks.size)
        assertEquals("MPSP_podcast_show_123", albumDetail.id)
    }

    @Test
    fun testLowQualityChannelFilterExcludesRandomSubscribersWhileKeepingVerifiedArtists() {
        assertFalse(InnerTubeParser.isLowQualityUserChannel("Metallica", "75.8M monthly audience"))
        assertFalse(InnerTubeParser.isLowQualityUserChannel("Bloodywood", "317K oyentes mensuales"))
        assertFalse(InnerTubeParser.isLowQualityUserChannel("Queen", "10M Subscribers"))
        // Legitimate emerging/independent artists with < 50K subscribers remain visible
        assertFalse(InnerTubeParser.isLowQualityUserChannel("Abel Meza", "800 suscriptores"))
        assertFalse(InnerTubeParser.isLowQualityUserChannel("Sofía Valdés", "3.4K subscribers"))

        // Generic genre spam, AI music channels, and low-quality reupload channels are excluded
        assertTrue(InnerTubeParser.isLowQualityUserChannel("HeavyPulse Metal", "2 subscribers"))
        assertTrue(InnerTubeParser.isLowQualityUserChannel("Heavy Metal Songs", "79 subscribers"))
        assertTrue(InnerTubeParser.isLowQualityUserChannel("Acordes de Metal", "114 suscriptores"))
        assertTrue(InnerTubeParser.isLowQualityUserChannel("Metal Scar Radio", "17.9K subscribers"))
        assertTrue(InnerTubeParser.isLowQualityUserChannel("Acordes de Metal Pro", "200K subscribers"))
        assertTrue(InnerTubeParser.isLowQualityUserChannel("Suno AI Music", "15K subscribers"))
        assertTrue(InnerTubeParser.isLowQualityUserChannel("Rock Covers - IA", "80K subscribers"))
        assertTrue(InnerTubeParser.isLowQualityUserChannel("Canciones 8D Slowed", "120K subscribers"))
    }

    @Test
    fun testParseStreamUrlPrefersMp4OverWebmForCompatibility() {
        val mixedJson = """
        {
          "streamingData": {
            "adaptiveFormats": [
              {
                "itag": 251,
                "mimeType": "audio/webm; codecs=\"opus\"",
                "bitrate": 160000,
                "url": "https://stream.audio/webm"
              },
              {
                "itag": 140,
                "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                "bitrate": 129000,
                "url": "https://stream.audio/m4a"
              }
            ]
          }
        }
        """.trimIndent()

        val selected = InnerTubeParser.parseStreamUrl(mixedJson, AudioQuality.HIGH_QUALITY)
        assertEquals("https://stream.audio/m4a", selected)
    }

    @Test
    fun testExplicitBadgeDetectionAndCleanVersionDeduplication() {
        val explicitJson = JSONObject("""
        {
          "playlistItemData": { "videoId": "vid_explicit" },
          "doubleTapCommand": {
            "watchEndpoint": {
              "videoId": "vid_explicit",
              "watchEndpointMusicSupportedConfigs": {
                "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" }
              }
            }
          },
          "badges": [
            {
              "musicInlineBadgeRenderer": {
                "icon": { "iconType": "MUSIC_EXPLICIT_BADGE" },
                "accessibilityData": {
                  "accessibilityData": { "label": "Explicit" }
                }
              }
            }
          ],
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "HUMBLE." }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Kendrick Lamar" }, { "text": " • " }, { "text": "2:57" }] }
              }
            }
          ]
        }
        """.trimIndent())

        val explicitTrack = InnerTubeParser.parseTrackItem(explicitJson)
        assertNotNull(explicitTrack)
        assertTrue("MUSIC_EXPLICIT_BADGE must set isExplicit=true", explicitTrack!!.isExplicit)

        val cleanVersion = OnlineTrack(
            id = "vid_clean",
            title = "HUMBLE. (Clean)",
            artist = "Kendrick Lamar",
            album = "DAMN.",
            durationMs = 177_000L,
            artworkUrl = null,
            isStudioTrack = true,
            isExplicit = false
        )
        val nonExplicitDup = explicitTrack.copy(id = "vid_unlabeled", isExplicit = false)

        val prioritized = InnerTubeParser.prioritizeExplicitTracks(
            listOf(cleanVersion, nonExplicitDup, explicitTrack)
        )
        assertEquals(1, prioritized.size)
        assertEquals("vid_explicit", prioritized[0].id)
    }

    @Test
    fun testParseArtistDetailAndDiscographyBrowseExtractsAllAlbums() {
        val artistOverviewJson = """
        {
          "header": {
            "musicImmersiveHeaderRenderer": {
              "title": { "runs": [{ "text": "Kendrick Lamar" }] }
            }
          },
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [
                {
                  "tabRenderer": {
                    "content": {
                      "sectionListRenderer": {
                        "contents": [
                          {
                            "musicCarouselShelfRenderer": {
                              "header": {
                                "musicCarouselShelfBasicHeaderRenderer": {
                                  "title": { "runs": [{ "text": "Álbumes" }] },
                                  "moreContentButton": {
                                    "buttonRenderer": {
                                      "navigationEndpoint": {
                                        "browseEndpoint": {
                                          "browseId": "MPAD_kendrick",
                                          "params": "ggMI..."
                                        }
                                      }
                                    }
                                  }
                                }
                              },
                              "contents": [
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "GNX" }] },
                                    "subtitle": { "runs": [{ "text": "2024" }] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "MPREb_gnx" }
                                    }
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

        val detail = InnerTubeParser.parseArtistDetail("UC_kendrick", artistOverviewJson)
        assertEquals("MPAD_kendrick", detail.albumsBrowseId)
        assertEquals("ggMI...", detail.albumsBrowseParams)
        assertEquals(1, detail.albums.size)
        assertEquals("GNX", detail.albums[0].title)

        val discographyGridJson = """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [
                {
                  "tabRenderer": {
                    "content": {
                      "sectionListRenderer": {
                        "contents": [
                          {
                            "gridRenderer": {
                              "items": [
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "GNX" }] },
                                    "subtitle": { "runs": [{ "text": "2024" }] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "MPREb_gnx" }
                                    }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "DAMN." }] },
                                    "subtitle": { "runs": [{ "text": "2017" }] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "MPREb_damn" }
                                    }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "good kid, m.A.A.d city" }] },
                                    "subtitle": { "runs": [{ "text": "2012" }] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "MPREb_gkmc" }
                                    }
                                  }
                                }
                              ],
                              "continuations": [
                                {
                                  "nextContinuationData": {
                                    "continuation": "next_album_page_token"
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

        val (parsedAlbums, token) = InnerTubeParser.parseArtistDiscographyBrowseWithContinuation(discographyGridJson)
        assertEquals(3, parsedAlbums.size)
        assertEquals("DAMN.", parsedAlbums[1].title)
        assertEquals("2012", parsedAlbums[2].year)
        assertEquals("next_album_page_token", token)
    }

    @Test
    fun testAbelMezaRetainedInLowQualityFilterAndArtistSearchParsingEvenWithLowSubscribers() {
        assertFalse(InnerTubeParser.isLowQualityUserChannel("Abel Meza", "12K subscribers"))
        assertFalse(InnerTubeParser.isLowQualityUserChannel("Abel Meza", "800 suscriptores"))

        val searchJson = """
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
                              "title": {
                                "runs": [
                                  {
                                    "text": "Abel Meza",
                                    "navigationEndpoint": {
                                      "browseEndpoint": {
                                        "browseId": "UC_abel_card",
                                        "browseEndpointContextSupportedConfigs": {
                                          "browseEndpointContextMusicConfig": {
                                            "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                                          }
                                        }
                                      }
                                    }
                                  }
                                ]
                              },
                              "subtitle": {
                                "runs": [{ "text": "Artist" }, { "text": " • " }, { "text": "800 suscriptores" }]
                              },
                              "thumbnail": {
                                "musicThumbnailRenderer": {
                                  "thumbnail": { "thumbnails": [{ "url": "https://yt3.googleusercontent.com/abel=w120-h120" }] }
                                }
                              }
                            }
                          },
                          {
                            "musicShelfRenderer": {
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "navigationEndpoint": {
                                      "browseEndpoint": {
                                        "browseId": "UC_abel_list",
                                        "browseEndpointContextSupportedConfigs": {
                                          "browseEndpointContextMusicConfig": {
                                            "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                                          }
                                        }
                                      }
                                    },
                                    "flexColumns": [
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": { "runs": [{ "text": "Abel Meza" }] }
                                        }
                                      },
                                      {
                                        "musicResponsiveListItemFlexColumnRenderer": {
                                          "text": { "runs": [{ "text": "12K subscribers" }] }
                                        }
                                      }
                                    ],
                                    "thumbnail": {
                                      "musicThumbnailRenderer": {
                                        "thumbnail": { "thumbnails": [{ "url": "https://yt3.googleusercontent.com/abel2=w120-h120" }] }
                                      }
                                    }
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

        val result = InnerTubeParser.parseMultiCategorySearch(searchJson)
        assertEquals(2, result.artists.size)
        assertEquals("Abel Meza", result.artists[0].name)
        assertEquals("UC_abel_card", result.artists[0].id)
        assertEquals("Abel Meza", result.artists[1].name)
        assertEquals("UC_abel_list", result.artists[1].id)
    }

    @Test
    fun testParseTrackItemRejectsArtistRowsAndQuickAccessSelectsSongsOnly() {
        val artistRowWithAudience = JSONObject("""
        {
          "navigationEndpoint": {
            "browseEndpoint": {
              "browseId": "UC_fuerza_regida",
              "browseEndpointContextSupportedConfigs": {
                "browseEndpointContextMusicConfig": {
                  "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                }
              }
            }
          },
          "playlistItemData": { "videoId": "unexpected_vid" },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Fuerza Regida" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "7,26 M de oyentes mensuales" }] }
              }
            }
          ]
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(artistRowWithAudience))

        val artistSubtitleMetricOnly = JSONObject("""
        {
          "playlistItemData": { "videoId": "artist_metric_vid" },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Fuerza Regida" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "7.26M monthly audience" }] }
              }
            }
          ]
        }
        """.trimIndent())
        assertNull(InnerTubeParser.parseTrackItem(artistSubtitleMetricOnly))

        val sampleFeed = org.nov0caina.sounder.online.model.HomeFeedData(
            popularArtists = listOf(
                org.nov0caina.sounder.online.model.OnlineArtistSummary(
                    id = "UC_fuerza_regida",
                    name = "Fuerza Regida",
                    avatarUrl = "https://art/fr.jpg",
                    subtitle = "7,26 M monthly audience"
                )
            ),
            quickPicks = listOf(
                org.nov0caina.sounder.online.model.OnlineTrack("s1", "Sin Fin De Lucro", "LA DIFERENCIA", "Album 1", 180_000L, "https://art/1.jpg"),
                org.nov0caina.sounder.online.model.OnlineTrack("s2", "Dreamer Hats", "Omar C", "Album 2", 190_000L, "https://art/2.jpg"),
                org.nov0caina.sounder.online.model.OnlineTrack("bogus_artist", "Fuerza Regida", "7,26 M subscribers", null, 0L, null)
            ),
            trendingTracks = listOf(
                org.nov0caina.sounder.online.model.OnlineTrack("s2", "Dreamer Hats", "Omar C", "Album 2", 190_000L, "https://art/2.jpg"),
                org.nov0caina.sounder.online.model.OnlineTrack("s3", "Kalashnikov", "Cartel de Santa", "Album 3", 210_000L, "https://art/3.jpg"),
                org.nov0caina.sounder.online.model.OnlineTrack("s4", "Curados y Alucinados", "Cartel de Santa", "Album 4", 205_000L, "https://art/4.jpg"),
                org.nov0caina.sounder.online.model.OnlineTrack("s5", "Extra Song", "Artist 5", "Album 5", 200_000L, "https://art/5.jpg"),
                org.nov0caina.sounder.online.model.OnlineTrack("s6", "Sixth Song", "Artist 6", "Album 6", 200_000L, "https://art/6.jpg")
            )
        )

        val selected = org.nov0caina.sounder.online.ui.HomeFeedViewModel.selectQuickAccessTracks(sampleFeed, maxTracks = 5)
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5"), selected.map { it.id })
    }

    @Test
    fun testCanonicalImageKeyAndArtistIdExtraction() {
        val sizeA = "https://yt3.googleusercontent.com/abc123=w120-h120-l90-rj"
        val sizeB = "https://YT3.googleusercontent.com/abc123=s800?foo=bar"
        val different = "https://yt3.googleusercontent.com/xyz999=w544-h544-l90-rj"
        assertEquals(
            InnerTubeParser.canonicalImageKey(sizeA),
            InnerTubeParser.canonicalImageKey(sizeB),
        )
        assertFalse(
            InnerTubeParser.canonicalImageKey(sizeA) == InnerTubeParser.canonicalImageKey(different)
        )

        val artistBrowseJson = """
        {
          "header": {
            "musicImmersiveHeaderRenderer": {
              "title": { "runs": [{ "text": "2Pac" }] },
              "thumbnail": {
                "musicThumbnailRenderer": {
                  "thumbnail": {
                    "thumbnails": [
                      { "url": "https://lh3.googleusercontent.com/pac_header=w1200-h500-p-l90-rj" }
                    ]
                  }
                }
              }
            }
          }
        }
        """.trimIndent()
        val detail = InnerTubeParser.parseArtistDetail("UC_2PAC", artistBrowseJson)
        assertEquals("2Pac", detail.name)
        assertEquals("https://lh3.googleusercontent.com/pac_header=w544-h544-l90-rj", detail.avatarUrl)

        val trackRenderer = JSONObject("""
        {
          "playlistItemData": { "videoId": "vid_changes" },
          "doubleTapCommand": {
            "watchEndpoint": {
              "videoId": "vid_changes",
              "watchEndpointMusicSupportedConfigs": {
                "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" }
              }
            }
          },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Changes" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": {
                  "runs": [
                    {
                      "text": "2Pac",
                      "navigationEndpoint": {
                        "browseEndpoint": {
                          "browseId": "UC_2PAC",
                          "browseEndpointContextSupportedConfigs": {
                            "browseEndpointContextMusicConfig": {
                              "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                            }
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
          ]
        }
        """.trimIndent())
        val track = InnerTubeParser.parseTrackItem(trackRenderer)
        assertNotNull(track)
        assertEquals("UC_2PAC", track?.artistId)
        assertEquals("2Pac", track?.artist)
    }

    @Test
    fun testParseTrackItemExtractsMenuAlbumAndArtistBrowseIdsWithoutOverwritingAlbumText() {
        val renderer = JSONObject("""
        {
          "playlistItemData": { "videoId": "atv_keine_lust" },
          "doubleTapCommand": {
            "watchEndpoint": {
              "videoId": "atv_keine_lust",
              "watchEndpointMusicSupportedConfigs": {
                "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" }
              }
            }
          },
          "menu": {
            "menuRenderer": {
              "items": [
                {
                  "menuNavigationItemRenderer": {
                    "text": { "runs": [{ "text": "Go to album" }] },
                    "navigationEndpoint": {
                      "browseEndpoint": {
                        "browseId": "MPREb_reise_reise",
                        "browseEndpointContextSupportedConfigs": {
                          "browseEndpointContextMusicConfig": {
                            "pageType": "MUSIC_PAGE_TYPE_ALBUM"
                          }
                        }
                      }
                    }
                  }
                },
                {
                  "menuNavigationItemRenderer": {
                    "text": { "runs": [{ "text": "Go to artist" }] },
                    "navigationEndpoint": {
                      "browseEndpoint": {
                        "browseId": "UC_rammstein",
                        "browseEndpointContextSupportedConfigs": {
                          "browseEndpointContextMusicConfig": {
                            "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                          }
                        }
                      }
                    }
                  }
                }
              ]
            }
          },
          "flexColumns": [
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Keine Lust" }] }
              }
            },
            {
              "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Song" }, { "text": " • " }, { "text": "Rammstein" }, { "text": " • " }, { "text": "3:43" }] }
              }
            }
          ]
        }
        """.trimIndent())

        val track = InnerTubeParser.parseTrackItem(renderer)
        assertNotNull(track)
        assertEquals("MPREb_reise_reise", track?.albumId)
        assertEquals("UC_rammstein", track?.artistId)
        assertNull(track?.album)
    }

    @Test
    fun testParseAlbumDetailRetainsOmvHijackedTracksForHealingAndDropsBonusVideosAndUgc() {
        val mixedAlbumJson = """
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
                              "title": { "runs": [{ "text": "Reise, Reise" }] },
                              "straplineTextOne": {
                                "runs": [
                                  {
                                    "text": "Rammstein",
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "UC_rammstein" }
                                    }
                                  }
                                ]
                              },
                              "subtitle": { "runs": [{ "text": "Album • 2004" }] }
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
                              "playlistItemData": { "videoId": "omv_reise" },
                              "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } },
                              "flexColumns": [{ "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Reise, Reise" }] } } }],
                              "fixedColumns": [{ "musicResponsiveListItemFixedColumnRenderer": { "text": { "runs": [{ "text": "4:11" }] } } }]
                            }
                          },
                          {
                            "musicResponsiveListItemRenderer": {
                              "playlistItemData": { "videoId": "atv_dalai" },
                              "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } } } },
                              "flexColumns": [{ "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Dalai Lama" }] } } }],
                              "fixedColumns": [{ "musicResponsiveListItemFixedColumnRenderer": { "text": { "runs": [{ "text": "5:39" }] } } }]
                            }
                          },
                          {
                            "musicResponsiveListItemRenderer": {
                              "playlistItemData": { "videoId": "omv_keine_lust" },
                              "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } },
                              "flexColumns": [{ "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Keine Lust" }] } } }],
                              "fixedColumns": [{ "musicResponsiveListItemFixedColumnRenderer": { "text": { "runs": [{ "text": "5:59" }] } } }]
                            }
                          },
                          {
                            "musicResponsiveListItemRenderer": {
                              "playlistItemData": { "videoId": "omv_dalai_dup" },
                              "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } },
                              "flexColumns": [{ "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Dalai Lama" }] } } }]
                            }
                          },
                          {
                            "musicResponsiveListItemRenderer": {
                              "playlistItemData": { "videoId": "omv_video_title" },
                              "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } },
                              "flexColumns": [{ "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Mein Teil (Official Video)" }] } } }]
                            }
                          },
                          {
                            "musicResponsiveListItemRenderer": {
                              "playlistItemData": { "videoId": "ugc_bonus" },
                              "doubleTapCommand": { "watchEndpoint": { "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_UGC" } } } },
                              "flexColumns": [{ "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Fan Live Clip" }] } } }]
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

        val detail = InnerTubeParser.parseAlbumDetail("MPREb_reise_reise", mixedAlbumJson)
        assertEquals(listOf("omv_reise", "atv_dalai", "omv_keine_lust"), detail.tracks.map { it.id })
        assertFalse(detail.tracks[0].isStudioTrack)
        assertTrue(detail.tracks[1].isStudioTrack)
        assertFalse(detail.tracks[2].isStudioTrack)
        assertTrue(detail.tracks.all { it.albumId == "MPREb_reise_reise" && it.artistId == "UC_rammstein" })
    }

    @Test
    fun testPrioritizeExplicitTracksBackfillsMissingAlbumMetadata() {
        val sparse = OnlineTrack(
            id = "atv_1",
            title = "Keine Lust",
            artist = "Rammstein",
            album = null,
            durationMs = 0L,
            artworkUrl = null,
            albumId = null,
            artistId = null,
            isExplicit = true,
        )
        val rich = OnlineTrack(
            id = "atv_2",
            title = "Keine Lust (Explicit)",
            artist = "Rammstein",
            album = "Reise, Reise",
            durationMs = 223_000L,
            artworkUrl = "https://lh3.googleusercontent.com/cover=w544-h544-l90-rj",
            albumId = "MPREb_reise_reise",
            artistId = "UC_rammstein",
            isExplicit = true,
            year = 2004,
            trackNumber = 4,
        )

        val merged = InnerTubeParser.prioritizeExplicitTracks(listOf(sparse, rich))
        assertEquals(1, merged.size)
        assertEquals("Reise, Reise", merged[0].album)
        assertEquals("MPREb_reise_reise", merged[0].albumId)
        assertEquals("UC_rammstein", merged[0].artistId)
        assertEquals(223_000L, merged[0].durationMs)
        assertEquals(2004, merged[0].year)
    }

    @Test
    fun testParseWatchNextRadioExtractsAtvAndCounterpartsWhileRejectingVideosAndSeed() {
        val watchNextJson = """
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
                                "continuations": [
                                  { "nextRadioContinuationData": { "continuation": "radio_cont_1" } }
                                ],
                                "contents": [
                                  {
                                    "playlistPanelVideoRenderer": {
                                      "videoId": "seed_vid_11",
                                      "title": { "runs": [{ "text": "Seed Track" }] },
                                      "longBylineText": { "runs": [{ "text": "Seed Band", "navigationEndpoint": { "browseEndpoint": { "browseId": "UC_seed" } } }] },
                                      "lengthText": { "runs": [{ "text": "3:45" }] },
                                      "navigationEndpoint": { "watchEndpoint": { "videoId": "seed_vid_11", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } } } }
                                    }
                                  },
                                  {
                                    "playlistPanelVideoRenderer": {
                                      "videoId": "omv_bad_123",
                                      "title": { "runs": [{ "text": "Video Track (Official Video)" }] },
                                      "longBylineText": { "runs": [{ "text": "Other Band" }] },
                                      "lengthText": { "runs": [{ "text": "4:00" }] },
                                      "navigationEndpoint": { "watchEndpoint": { "videoId": "omv_bad_123", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } }
                                    }
                                  },
                                  {
                                    "playlistPanelVideoWrapperRenderer": {
                                      "primaryRenderer": {
                                        "playlistPanelVideoRenderer": {
                                          "videoId": "omv_wrapped",
                                          "title": { "runs": [{ "text": "Wrapped Song" }] },
                                          "longBylineText": { "runs": [{ "text": "Peer Band" }] },
                                          "navigationEndpoint": { "watchEndpoint": { "videoId": "omv_wrapped", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } }
                                        }
                                      },
                                      "counterpart": [
                                        {
                                          "counterpartRenderer": {
                                            "playlistPanelVideoRenderer": {
                                              "videoId": "atv_rescued",
                                              "title": { "runs": [{ "text": "Wrapped Song" }] },
                                              "longBylineText": {
                                                "runs": [
                                                  { "text": "Peer Band", "navigationEndpoint": { "browseEndpoint": { "browseId": "UC_peer" } } },
                                                  { "text": " • " },
                                                  { "text": "Peer Album", "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_peer" } } },
                                                  { "text": " • " },
                                                  { "text": "2023" }
                                                ]
                                              },
                                              "lengthText": { "runs": [{ "text": "4:12" }] },
                                              "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/p=w120-h120-l90-rj", "width": 120, "height": 120 }] },
                                              "navigationEndpoint": { "watchEndpoint": { "videoId": "atv_rescued", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } } } }
                                            }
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
                    }
                  ]
                }
              }
            }
          }
        }
        """.trimIndent()

        val (tracks, nextToken) = InnerTubeParser.parseWatchNextRadio(watchNextJson, excludeSeedVideoId = "seed_vid_11")
        assertEquals("radio_cont_1", nextToken)
        assertEquals(listOf("atv_rescued"), tracks.map { it.id })
        assertEquals("Peer Band", tracks[0].artist)
        assertEquals("UC_peer", tracks[0].artistId)
        assertEquals("Peer Album", tracks[0].album)
        assertEquals("MPREb_peer", tracks[0].albumId)
        assertEquals(2023, tracks[0].year)
        assertEquals(252_000L, tracks[0].durationMs)
    }

    @Test
    fun testIsCategorySpamChannelRejectsBeatFarmsHomonymsAndMicroChannels() {
        // Homonyms rejected in their matching category
        assertTrue(InnerTubeParser.isCategorySpamChannel("Electronic", "152K monthly audience", "Electronic music artists"))
        assertTrue(InnerTubeParser.isCategorySpamChannel("Focus", "172K monthly audience", "Focus"))

        // Micro-channels and genre spam labels rejected in category mode even with subscriber counts
        assertTrue(InnerTubeParser.isCategorySpamChannel("Electronic music explorer", "66 subscribers", "Electronic music artists"))
        assertTrue(InnerTubeParser.isCategorySpamChannel("Electronic Work Music", "18 subscribers", "Electronic music artists"))
        assertTrue(InnerTubeParser.isCategorySpamChannel("Electronic Music", "12 subscribers", "Electronic music artists"))

        // Beat-farm / non-artist channels rejected EVEN WITH monthly audience
        assertTrue(InnerTubeParser.isCategorySpamChannel("Hip hop beats", "103K monthly audience", "Hip Hop artists"))
        assertTrue(InnerTubeParser.isCategorySpamChannel("Hip Hop Harry", "500K monthly audience", "Hip Hop artists"))

        // Real iconic artists preserved
        assertFalse(InnerTubeParser.isCategorySpamChannel("Daft Punk", "28M monthly audience", "Electronic music artists"))
        assertFalse(InnerTubeParser.isCategorySpamChannel("2Pac", "40M monthly audience", "Hip Hop artists"))

        // Allowlisted emerging artists (Abel Meza) preserved in category mode; un-spam emerging artists
        // remain preserved in manual search (isLowQualityUserChannel)
        assertTrue(InnerTubeParser.isCategorySpamChannel("Bedroom Producer", "1.2K subscribers", "Rock artists"))
        assertFalse(
            InnerTubeParser.isCategorySpamChannel(
                "Abel Meza",
                "1.2K subscribers",
                "Christian worship artists",
                allowlistedNormNames = setOf("abel meza"),
            )
        )
        assertFalse(InnerTubeParser.isLowQualityUserChannel("Abel Meza", "1.2K subscribers"))
    }

    @Test
    fun testParseMoodsAndGenresDirectoryCategoryPayloadAndPlaylistAtvTracks() {
        val dirJson = """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [{
                        "gridRenderer": {
                          "items": [
                            {
                              "musicNavigationButtonRenderer": {
                                "buttonText": { "runs": [{ "text": "Hip-Hop" }] },
                                "clickCommand": {
                                  "browseEndpoint": {
                                    "browseId": "FEmusic_moods_and_genres_category",
                                    "params": "ggMPOg1uX1l3SU4="
                                  }
                                }
                              }
                            },
                            {
                              "musicNavigationButtonRenderer": {
                                "buttonText": { "runs": [{ "text": "Dance & Electronic" }] },
                                "clickCommand": {
                                  "browseEndpoint": {
                                    "browseId": "FEmusic_moods_and_genres_category",
                                    "params": "ggMPOg1uX1hZ"
                                  }
                                }
                              }
                            }
                          ]
                        }
                      }]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()

        val dir = InnerTubeParser.parseMoodsAndGenresDirectory(dirJson)
        assertEquals(2, dir.size)
        assertEquals("Hip-Hop", dir[0].title)
        assertEquals("FEmusic_moods_and_genres_category", dir[0].browseId)
        assertEquals("ggMPOg1uX1l3SU4=", dir[0].params)

        val categoryJson = """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "musicCarouselShelfRenderer": {
                            "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Playlists" }] } } },
                            "contents": [{
                              "musicTwoRowItemRenderer": {
                                "title": { "runs": [{ "text": "Hip-Hop Heavy Hitters" }] },
                                "navigationEndpoint": {
                                  "browseEndpoint": {
                                    "browseId": "RDCLAK5uy_k_hiphop",
                                    "browseEndpointContextSupportedConfigs": {
                                      "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" }
                                    }
                                  }
                                }
                              }
                            }]
                          }
                        },
                        {
                          "musicCarouselShelfRenderer": {
                            "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Featured Artists" }] } } },
                            "contents": [{
                              "musicTwoRowItemRenderer": {
                                "title": { "runs": [{ "text": "Kendrick Lamar" }] },
                                "subtitle": { "runs": [{ "text": "65M monthly audience" }] },
                                "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/kl=w120-h120" }] } } },
                                "navigationEndpoint": {
                                  "browseEndpoint": {
                                    "browseId": "UC_kendrick",
                                    "browseEndpointContextSupportedConfigs": {
                                      "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                                    }
                                  }
                                }
                              }
                            }]
                          }
                        }
                      ]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()

        val catPayload = InnerTubeParser.parseCategoryBrowsePayload(categoryJson)
        assertEquals(listOf("VLRDCLAK5uy_k_hiphop"), catPayload.playlistBrowseIds)
        assertEquals(listOf("UC_kendrick"), catPayload.artists.map { it.id })

        val playlistJson = """
        {
          "contents": {
            "twoColumnBrowseResultsRenderer": {
              "secondaryContents": {
                "sectionListRenderer": {
                  "contents": [{
                    "musicPlaylistShelfRenderer": {
                      "contents": [
                        {
                          "musicResponsiveListItemRenderer": {
                            "playlistItemData": { "videoId": "atv_2pac" },
                            "doubleTapCommand": {
                              "watchEndpoint": {
                                "videoId": "atv_2pac",
                                "watchEndpointMusicSupportedConfigs": {
                                  "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" }
                                }
                              }
                            },
                            "flexColumns": [
                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "All Eyez On Me" }] } } },
                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "2Pac", "navigationEndpoint": { "browseEndpoint": { "browseId": "UC_2pac" } } }] } } }
                            ]
                          }
                        },
                        {
                          "musicResponsiveListItemRenderer": {
                            "playlistItemData": { "videoId": "omv_bad" },
                            "doubleTapCommand": {
                              "watchEndpoint": {
                                "videoId": "omv_bad",
                                "watchEndpointMusicSupportedConfigs": {
                                  "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" }
                                }
                              }
                            },
                            "flexColumns": [
                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Official Video" }] } } },
                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Other" }] } } }
                            ]
                          }
                        }
                      ]
                    }
                  }]
                }
              }
            }
          }
        }
        """.trimIndent()

        val plTracks = InnerTubeParser.parsePlaylistBrowseTracks(playlistJson)
        assertEquals(listOf("atv_2pac"), plTracks.map { it.id })
        assertEquals("2Pac", plTracks[0].artist)
        assertEquals("UC_2pac", plTracks[0].artistId)
    }
}
