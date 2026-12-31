import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ArchiveSourceMatch, ArchiveSourceMatch_JsonCodec, ArchiveSourceMatch_UEBACodec} from './ArchiveSourceMatch.js'

export class ArchiveSearchEvidence implements BaboonGeneratedLatest {
    private readonly _sessionId: string;
    private readonly _matches: Array<ArchiveSourceMatch>;

    constructor(sessionId: string, matches: Array<ArchiveSourceMatch>) {
        this._sessionId = sessionId
        this._matches = matches
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get matches(): Array<ArchiveSourceMatch> {
        return this._matches;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            matches: this._matches
        };
    }

    public with(overrides: {sessionId?: string; matches?: Array<ArchiveSourceMatch>}): ArchiveSearchEvidence {
        return new ArchiveSearchEvidence(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'matches' in overrides ? overrides.matches! : this._matches
        );
    }

    public static fromPlain(obj: {sessionId: string; matches: Array<ArchiveSourceMatch>}): ArchiveSearchEvidence {
        return new ArchiveSearchEvidence(
            obj.sessionId,
            obj.matches
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveSearchEvidence.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveSearchEvidence.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveSearchEvidence'
    public baboonTypeIdentifier() {
        return ArchiveSearchEvidence.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ArchiveSearchEvidence.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ArchiveSearchEvidence.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ArchiveSearchEvidence.BaboonMinReaderVersions
    }
    public static jsonCodec(): ArchiveSearchEvidence_JsonCodec {
        return ArchiveSearchEvidence_JsonCodec.instance
    }
    public static binCodec(): ArchiveSearchEvidence_UEBACodec {
        return ArchiveSearchEvidence_UEBACodec.instance
    }
}

export class ArchiveSearchEvidence_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveSearchEvidence): unknown {
        if (this !== ArchiveSearchEvidence_JsonCodec.lazyInstance.value) {
          return ArchiveSearchEvidence_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "matches": Array.from(value.matches).map(item => ArchiveSourceMatch_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArchiveSearchEvidence {
        if (this !== ArchiveSearchEvidence_JsonCodec .lazyInstance.value) {
            return ArchiveSearchEvidence_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ArchiveSearchEvidence (
            obj["sessionId"] as string,
            (obj["matches"] as unknown[]).map(item => ArchiveSourceMatch_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveSearchEvidence_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveSearchEvidence_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveSearchEvidence'
    public baboonTypeIdentifier() {
        return ArchiveSearchEvidence_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveSearchEvidence_JsonCodec())
    public static get instance(): ArchiveSearchEvidence_JsonCodec {
        return ArchiveSearchEvidence_JsonCodec.lazyInstance.value
    }
}

export class ArchiveSearchEvidence_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveSearchEvidence, writer: BaboonBinWriter): void {
        if (this !== ArchiveSearchEvidence_UEBACodec.lazyInstance.value) {
            ArchiveSearchEvidence_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.matches).length);
            for (const item of value.matches) {
                ArchiveSourceMatch_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            BinTools.writeI32(writer, Array.from(value.matches).length);
            for (const item of value.matches) {
                ArchiveSourceMatch_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ArchiveSearchEvidence {
        if (this !== ArchiveSearchEvidence_UEBACodec .lazyInstance.value) {
            return ArchiveSearchEvidence_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const matches = Array.from({ length: BinTools.readCount(reader) }, () => ArchiveSourceMatch_UEBACodec.instance.decode(ctx, reader));
        return new ArchiveSearchEvidence(
            sessionId,
            matches,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveSearchEvidence_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveSearchEvidence_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveSearchEvidence'
    public baboonTypeIdentifier() {
        return ArchiveSearchEvidence_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveSearchEvidence_UEBACodec())
    public static get instance(): ArchiveSearchEvidence_UEBACodec {
        return ArchiveSearchEvidence_UEBACodec.lazyInstance.value
    }
}