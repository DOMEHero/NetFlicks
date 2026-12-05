// Generated from lib/utils/m3u8-utils.ts. Run node scripts/build-android-playlist-filter.mjs to update.
"use strict";
var NetFlicksPlaylist = (() => {
  var __defProp = Object.defineProperty;
  var __getOwnPropDesc = Object.getOwnPropertyDescriptor;
  var __getOwnPropNames = Object.getOwnPropertyNames;
  var __hasOwnProp = Object.prototype.hasOwnProperty;
  var __export = (target, all) => {
    for (var name in all)
      __defProp(target, name, { get: all[name], enumerable: true });
  };
  var __copyProps = (to, from, except, desc) => {
    if (from && typeof from === "object" || typeof from === "function") {
      for (let key of __getOwnPropNames(from))
        if (!__hasOwnProp.call(to, key) && key !== except)
          __defProp(to, key, { get: () => from[key], enumerable: !(desc = __getOwnPropDesc(from, key)) || desc.enumerable });
    }
    return to;
  };
  var __toCommonJS = (mod) => __copyProps(__defProp({}, "__esModule", { value: true }), mod);

  // lib/utils/m3u8-utils.ts
  var m3u8_utils_exports = {};
  __export(m3u8_utils_exports, {
    filterM3u8Ad: () => filterM3u8Ad
  });

  // lib/utils/m3u8-duration-grid.ts
  var NTSC_LIKE_MILLISECOND_FRACTIONS = /* @__PURE__ */ new Set([
    33,
    67,
    133,
    167,
    233,
    267,
    333,
    367,
    433,
    467,
    533,
    567,
    633,
    667,
    733,
    767,
    833,
    867,
    933,
    967
  ]);
  var FILM_24_LIKE_MILLISECOND_FRACTIONS = /* @__PURE__ */ new Set([
    2,
    4,
    6,
    8,
    12,
    16,
    20,
    24
  ]);
  function millisecondFraction(duration) {
    const fractionalSeconds = Math.abs(duration - Math.trunc(duration));
    return Math.round(fractionalSeconds * 1e3) % 1e3;
  }
  function matchingRatio(samples, fractions) {
    if (samples.length === 0) return 0;
    const matches = samples.reduce((count, sample) => fractions.has(millisecondFraction(sample.duration)) ? count + 1 : count, 0);
    return matches / samples.length;
  }
  function hasDominantNtscLikeGrid(samples) {
    return samples.length >= 4 && matchingRatio(samples, NTSC_LIKE_MILLISECOND_FRACTIONS) > 0.3;
  }
  function hasDominantFilm24LikeGrid(samples) {
    return samples.length >= 4 && matchingRatio(samples, FILM_24_LIKE_MILLISECOND_FRACTIONS) > 0.35;
  }
  function isSmallNtscLikeBlock(samples) {
    return samples.length >= 2 && samples.length <= 10 && matchingRatio(samples, NTSC_LIKE_MILLISECOND_FRACTIONS) >= 0.8;
  }
  function isSmallIntegerDurationBlock(samples) {
    if (samples.length < 2 || samples.length > 10) return false;
    const integerDurations = samples.reduce((count, sample) => millisecondFraction(sample.duration) === 0 ? count + 1 : count, 0);
    return integerDurations >= 2 && integerDurations / samples.length >= 0.75;
  }

  // lib/utils/m3u8-ad-pattern.ts
  function unwrapProxyUrl(url) {
    if (!url.includes("/api/proxy?url=")) return url;
    try {
      const match = url.match(/[?&]url=([^&]+)/);
      return match?.[1] ? decodeURIComponent(match[1]) : url;
    } catch {
      return url;
    }
  }
  function extractFilename(url) {
    try {
      const unwrappedUrl = unwrapProxyUrl(url);
      const path = unwrappedUrl.includes("://") ? new URL(unwrappedUrl).pathname : unwrappedUrl;
      return path.split("/").pop() || "";
    } catch {
      return url.split("/").pop() || "";
    }
  }
  function findCommonPrefix(strings) {
    if (strings.length < 2) return "";
    let prefix = "";
    for (let index = 0; index < strings[0].length; index += 1) {
      const character = strings[0][index];
      if (!strings.every((value) => value[index] === character)) break;
      prefix += character;
    }
    return prefix;
  }
  function extractSegmentLocation(url) {
    try {
      const unwrappedUrl = unwrapProxyUrl(url);
      const parsedUrl = unwrappedUrl.includes("://") ? new URL(unwrappedUrl) : null;
      const path = parsedUrl?.pathname || unwrappedUrl;
      const lastSlash = path.lastIndexOf("/");
      return {
        origin: parsedUrl?.origin || "",
        pathPrefix: lastSlash >= 0 ? path.substring(0, lastSlash + 1) : ""
      };
    } catch {
      const lastSlash = url.lastIndexOf("/");
      return {
        origin: "",
        pathPrefix: lastSlash >= 0 ? url.substring(0, lastSlash + 1) : ""
      };
    }
  }
  function learnMainPattern(blocks) {
    const mainBlock = blocks.length > 0 ? blocks.reduce((largest, block) => block.segments.length > largest.segments.length ? block : largest) : null;
    if (!mainBlock || mainBlock.segments.length === 0) {
      return {
        filenameRegex: null,
        avgDuration: 0,
        commonPrefix: "",
        pathPrefix: "",
        origin: "",
        usesNtscLikeGrid: false,
        usesFilm24LikeGrid: false
      };
    }
    const filenames = mainBlock.segments.map((segment) => extractFilename(segment.url));
    const commonPrefix = findCommonPrefix(filenames);
    const totalDuration = mainBlock.segments.reduce((sum, segment) => sum + segment.duration, 0);
    const avgDuration = totalDuration / mainBlock.segments.length;
    const escapedPrefix = commonPrefix.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
    const filenameRegex = commonPrefix.length >= 2 ? new RegExp(`^${escapedPrefix}`) : null;
    const location = extractSegmentLocation(mainBlock.segments[0].url);
    return {
      filenameRegex,
      avgDuration,
      commonPrefix,
      ...location,
      usesNtscLikeGrid: hasDominantNtscLikeGrid(mainBlock.segments),
      usesFilm24LikeGrid: hasDominantFilm24LikeGrid(mainBlock.segments)
    };
  }

  // lib/utils/m3u8-ad-signatures.ts
  function findDuplicateSignatureBlockIndices(blocks) {
    const duplicateIndices = /* @__PURE__ */ new Set();
    if (blocks.length < 2) return duplicateIndices;
    let mainBlockIndex = -1;
    let maxSegments = 0;
    blocks.forEach((block, index) => {
      if (block.segments.length > maxSegments) {
        maxSegments = block.segments.length;
        mainBlockIndex = index;
      }
    });
    const mainSegments = mainBlockIndex >= 0 ? blocks[mainBlockIndex].segments : [];
    const mainAvgDuration = mainSegments.length > 0 ? mainSegments.reduce((sum, segment) => sum + segment.duration, 0) / mainSegments.length : 0;
    const signatureMap = /* @__PURE__ */ new Map();
    blocks.forEach((block, index) => {
      if (block.segments.length < 3) return;
      const firstDuration = block.segments[0].duration;
      const isUniform = block.segments.every((segment) => Math.abs(segment.duration - firstDuration) < 5e-3);
      const matchesMainDuration = mainAvgDuration > 0 && Math.abs(firstDuration - mainAvgDuration) < 0.05;
      if (isUniform && matchesMainDuration) return;
      const signature = block.segments.map((segment) => segment.duration.toFixed(3)).join(",");
      const matchingBlocks = signatureMap.get(signature) || [];
      matchingBlocks.push(index);
      signatureMap.set(signature, matchingBlocks);
    });
    const maxOccurrences = Math.max(2, Math.floor(blocks.length * 0.3));
    signatureMap.forEach((indices) => {
      if (indices.length < 2 || indices.length > maxOccurrences) return;
      indices.forEach((index) => {
        const isClearlySmallerThanMain = blocks[index].segments.length < maxSegments * 0.8;
        if (index !== mainBlockIndex && isClearlySmallerThanMain) {
          duplicateIndices.add(index);
        }
      });
    });
    return duplicateIndices;
  }

  // lib/utils/m3u8-ad-scoring.ts
  var AD_PATH_KEYWORDS = [
    "advert",
    "preroll",
    "midroll",
    "postroll",
    "dai",
    "vast",
    "ima",
    "adjump",
    "commercial",
    "sponsor"
  ];
  function scoreKeywords(block, extraKeywords) {
    const keywords = [
      ...AD_PATH_KEYWORDS,
      ...extraKeywords.filter((keyword) => keyword.length > 2)
    ];
    return block.segments.reduce((score, segment) => {
      const url = segment.url.toLowerCase();
      return keywords.some((keyword) => url.includes(keyword.toLowerCase())) ? score + 2.5 : score;
    }, 0);
  }
  function scoreFilenameMismatch(block, mainPattern) {
    if (!mainPattern.filenameRegex || block.segments.length === 0) return 0;
    const allMismatch = block.segments.every((segment) => !mainPattern.filenameRegex?.test(extractFilename(segment.url)));
    return allMismatch ? 1.5 : 0;
  }
  function scoreLocationMismatch(block, mainPattern) {
    if (!mainPattern.pathPrefix && !mainPattern.origin || block.segments.length === 0) {
      return 0;
    }
    const locations = block.segments.map((segment) => extractSegmentLocation(segment.url));
    const allPathsMismatch = locations.every((location) => location.pathPrefix !== mainPattern.pathPrefix);
    if (allPathsMismatch) return 5;
    const allOriginsMismatch = locations.every((location) => Boolean(mainPattern.origin && location.origin) && location.origin !== mainPattern.origin);
    return allOriginsMismatch ? 3.5 : 0;
  }
  function scoreDurationMismatch(block, mainPattern) {
    if (mainPattern.avgDuration <= 0 || block.segments.length === 0 || block.segments.length > 6) {
      return 0;
    }
    const blockAverage = block.segments.reduce((sum, segment) => sum + segment.duration, 0) / block.segments.length;
    const durationRatio = blockAverage / mainPattern.avgDuration;
    return durationRatio < 0.6 || durationRatio > 1.8 ? 1.5 : 0;
  }
  function scoreDurationGrid(block, mainPattern) {
    if (!mainPattern.usesNtscLikeGrid && isSmallNtscLikeBlock(block.segments)) {
      return 3.5;
    }
    if (mainPattern.usesFilm24LikeGrid && isSmallIntegerDurationBlock(block.segments)) {
      return 3.5;
    }
    return 0;
  }
  function scoreBlock(block, mainPattern, extraKeywords = [], isDuplicateSignature = false) {
    if (block.hasCueTag || isDuplicateSignature) return 10;
    return scoreKeywords(block, extraKeywords) + scoreFilenameMismatch(block, mainPattern) + scoreLocationMismatch(block, mainPattern) + scoreDurationMismatch(block, mainPattern) + scoreDurationGrid(block, mainPattern);
  }
  var THRESHOLDS = {
    HIGH: 5,
    LOW: 3
  };
  function shouldFilterBlock(score, threshold = THRESHOLDS.HIGH) {
    return score >= threshold;
  }

  // lib/utils/m3u8-ad-detector.ts
  function parseBlocks(lines) {
    const blocks = [];
    let currentBlock = {
      segments: [],
      startLineIndex: 0,
      endLineIndex: 0,
      hasCueTag: false
    };
    for (let index = 0; index < lines.length; index += 1) {
      const line = lines[index].trim();
      if (line.startsWith("#EXT-X-CUE-OUT") || line.startsWith("#EXT-X-CUE-IN")) {
        currentBlock.hasCueTag = true;
      }
      if (line === "#EXT-X-DISCONTINUITY") {
        if (currentBlock.segments.length > 0) {
          currentBlock.endLineIndex = index - 1;
          blocks.push(currentBlock);
        }
        currentBlock = {
          segments: [],
          startLineIndex: index + 1,
          endLineIndex: 0,
          hasCueTag: false
        };
        continue;
      }
      if (!line.startsWith("#EXTINF:")) continue;
      const durationMatch = line.match(/#EXTINF:([\d.]+)/);
      const duration = durationMatch ? Number.parseFloat(durationMatch[1]) : 0;
      const url = lines[index + 1]?.trim();
      if (url && !url.startsWith("#")) {
        currentBlock.segments.push({
          url,
          duration,
          lineIndex: index + 1
        });
      }
    }
    if (currentBlock.segments.length > 0) {
      currentBlock.endLineIndex = lines.length - 1;
      blocks.push(currentBlock);
    }
    return blocks;
  }

  // lib/utils/m3u8-utils.ts
  var INTERSTITIAL_DATERANGE_MARKERS = [
    'class="com.apple.hls.interstitial"',
    "x-asset-uri=",
    "x-asset-list=",
    "x-playout-limit=",
    "x-resume-offset=",
    "x-restrict=",
    'cue="once"'
  ];
  var AUXILIARY_AD_TAG_PREFIXES = [
    "#EXT-X-ASSET:",
    "#EXT-X-CUE-OUT-CONT",
    "#EXT-X-PLACEMENT-OPPORTUNITY",
    "#EXT-OATCLS-SCTE35",
    "#EXT-X-SCTE35"
  ];
  var SEGMENT_METADATA_PREFIXES = [
    "#EXTINF:",
    "#EXT-X-BYTERANGE:",
    "#EXT-X-DISCONTINUITY",
    "#EXT-X-PROGRAM-DATE-TIME:"
  ];
  function normalizeKeywords(keywords) {
    return [...new Set(
      keywords.map((keyword) => keyword.trim().toLowerCase()).filter((keyword) => keyword.length > 0)
    )];
  }
  function hasKeywordMatch(line, normalizedKeywords) {
    if (normalizedKeywords.length === 0) {
      return false;
    }
    const lowerLine = line.toLowerCase();
    return normalizedKeywords.some((keyword) => lowerLine.includes(keyword));
  }
  function isInterstitialDateRange(trimmedLine, normalizedKeywords) {
    if (!trimmedLine.startsWith("#EXT-X-DATERANGE:")) {
      return false;
    }
    const lowerLine = trimmedLine.toLowerCase();
    return INTERSTITIAL_DATERANGE_MARKERS.some((marker) => lowerLine.includes(marker)) || hasKeywordMatch(trimmedLine, normalizedKeywords);
  }
  function isAuxiliaryAdMetadataLine(trimmedLine, normalizedKeywords) {
    return AUXILIARY_AD_TAG_PREFIXES.some((prefix) => trimmedLine.startsWith(prefix)) || trimmedLine.startsWith("#EXT-X-DATERANGE:") && hasKeywordMatch(trimmedLine, normalizedKeywords);
  }
  function filterM3u8Ad(content, baseUrl, mode = "heuristic", customKeywords = []) {
    if (!content) return "";
    if (mode === "off") return content;
    const normalizedKeywords = normalizeKeywords(customKeywords);
    let effectiveBaseUrl = baseUrl;
    if (baseUrl.includes("/api/proxy?url=")) {
      try {
        const urlMatch = baseUrl.match(/[?&]url=([^&]+)/);
        if (urlMatch && urlMatch[1]) {
          effectiveBaseUrl = decodeURIComponent(urlMatch[1]);
        }
      } catch {
      }
    }
    const basePath = effectiveBaseUrl.substring(0, effectiveBaseUrl.lastIndexOf("/") + 1);
    let origin = "";
    try {
      origin = new URL(effectiveBaseUrl).origin;
    } catch {
    }
    const hasKeywordMatchInPlaylist = hasKeywordMatch(content, normalizedKeywords);
    const hasCueTag = content.includes("#EXT-X-CUE-OUT") || content.includes("#EXT-X-CUE-IN");
    const lines = content.split(/\r?\n/);
    const adLineIndices = /* @__PURE__ */ new Set();
    if (!hasCueTag && (mode === "heuristic" || mode === "aggressive")) {
      const blocks = parseBlocks(lines);
      if (blocks.length > 0) {
        const mainPattern = learnMainPattern(blocks);
        const duplicateIndices = findDuplicateSignatureBlockIndices(blocks);
        for (let blockIdx = 0; blockIdx < blocks.length; blockIdx++) {
          const block = blocks[blockIdx];
          const isDuplicate = duplicateIndices.has(blockIdx);
          const score = scoreBlock(block, mainPattern, normalizedKeywords, isDuplicate);
          const threshold = mode === "aggressive" ? 3 : 5;
          if (shouldFilterBlock(score, threshold)) {
            for (const segment of block.segments) {
              adLineIndices.add(segment.lineIndex);
              adLineIndices.add(segment.lineIndex - 1);
            }
          } else if (block.segments.length > 0) {
            for (const segment of block.segments) {
              const singleSegmentBlock = {
                segments: [segment],
                hasCueTag: false,
                startLineIndex: segment.lineIndex - 1,
                endLineIndex: segment.lineIndex
              };
              const segmentScore = scoreBlock(singleSegmentBlock, mainPattern, normalizedKeywords);
              if (segmentScore >= 4) {
                adLineIndices.add(segment.lineIndex);
                adLineIndices.add(segment.lineIndex - 1);
              }
            }
          }
        }
      }
    }
    const processedLines = [];
    let hasKeptMediaLine = false;
    let insideCueAdBlock = false;
    for (let i = 0; i < lines.length; i++) {
      const line = lines[i];
      const trimmedLine = line.trim();
      if (adLineIndices.has(i)) {
        continue;
      }
      if (isInterstitialDateRange(trimmedLine, normalizedKeywords) || isAuxiliaryAdMetadataLine(trimmedLine, normalizedKeywords)) {
        continue;
      }
      if (trimmedLine.startsWith("#EXT-X-CUE-OUT")) {
        insideCueAdBlock = true;
        if (processedLines.length > 0 && processedLines[processedLines.length - 1].trim() === "#EXT-X-DISCONTINUITY") {
          processedLines.pop();
        }
        continue;
      }
      if (trimmedLine.startsWith("#EXT-X-CUE-IN")) {
        insideCueAdBlock = false;
        if (i + 1 < lines.length && lines[i + 1].trim() === "#EXT-X-DISCONTINUITY") {
          i++;
        }
        continue;
      }
      if (insideCueAdBlock) {
        continue;
      }
      if (normalizedKeywords.length > 0 && hasKeywordMatchInPlaylist && hasKeywordMatch(trimmedLine, normalizedKeywords)) {
        while (processedLines.length > 0) {
          const lastIndex = processedLines.length - 1;
          const lastLine = processedLines[lastIndex].trim();
          if (SEGMENT_METADATA_PREFIXES.some((prefix) => lastLine.startsWith(prefix))) {
            processedLines.pop();
          } else {
            break;
          }
        }
        continue;
      }
      if (trimmedLine === "#EXT-X-DISCONTINUITY") {
        if (!hasKeptMediaLine || processedLines[processedLines.length - 1].trim() === "#EXT-X-DISCONTINUITY") {
          continue;
        }
        processedLines.push(line);
        continue;
      }
      if (!trimmedLine || trimmedLine.startsWith("http") || trimmedLine.startsWith("blob:")) {
        processedLines.push(line);
        if (trimmedLine && !trimmedLine.startsWith("#")) {
          hasKeptMediaLine = true;
        }
        continue;
      }
      if (trimmedLine.startsWith("#")) {
        if (trimmedLine.includes('URI="')) {
          processedLines.push(line.replace(/URI="([^"]+)"/g, (match, uri) => {
            if (uri.startsWith("http")) return match;
            if (uri.startsWith("/")) {
              return `URI="${origin}${uri}"`;
            }
            return `URI="${basePath}${uri}"`;
          }));
        } else {
          processedLines.push(line);
        }
        continue;
      }
      if (trimmedLine.startsWith("/")) {
        processedLines.push(origin ? `${origin}${trimmedLine}` : trimmedLine);
      } else {
        processedLines.push(`${basePath}${trimmedLine}`);
      }
      hasKeptMediaLine = true;
    }
    while (processedLines.length > 0 && processedLines[processedLines.length - 1].trim() === "#EXT-X-DISCONTINUITY") {
      processedLines.pop();
    }
    return processedLines.join("\n");
  }
  return __toCommonJS(m3u8_utils_exports);
})();
