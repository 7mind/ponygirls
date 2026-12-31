import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Facet, Facet_JsonCodec, Facet_UEBACodec} from './Facet.js'

export class FacetsResult implements BaboonGeneratedLatest {
    private readonly _projects: Array<Facet>;
    private readonly _branches: Array<Facet>;
    private readonly _tags: Array<Facet>;

    constructor(projects: Array<Facet>, branches: Array<Facet>, tags: Array<Facet>) {
        this._projects = projects
        this._branches = branches
        this._tags = tags
    }

    public get projects(): Array<Facet> {
        return this._projects;
    }
    public get branches(): Array<Facet> {
        return this._branches;
    }
    public get tags(): Array<Facet> {
        return this._tags;
    }

    public toJSON(): Record<string, unknown> {
        return {
            projects: this._projects,
            branches: this._branches,
            tags: this._tags
        };
    }

    public with(overrides: {projects?: Array<Facet>; branches?: Array<Facet>; tags?: Array<Facet>}): FacetsResult {
        return new FacetsResult(
            'projects' in overrides ? overrides.projects! : this._projects,
            'branches' in overrides ? overrides.branches! : this._branches,
            'tags' in overrides ? overrides.tags! : this._tags
        );
    }

    public static fromPlain(obj: {projects: Array<Facet>; branches: Array<Facet>; tags: Array<Facet>}): FacetsResult {
        return new FacetsResult(
            obj.projects,
            obj.branches,
            obj.tags
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return FacetsResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return FacetsResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#FacetsResult'
    public baboonTypeIdentifier() {
        return FacetsResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return FacetsResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return FacetsResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return FacetsResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): FacetsResult_JsonCodec {
        return FacetsResult_JsonCodec.instance
    }
    public static binCodec(): FacetsResult_UEBACodec {
        return FacetsResult_UEBACodec.instance
    }
}

export class FacetsResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: FacetsResult): unknown {
        if (this !== FacetsResult_JsonCodec.lazyInstance.value) {
          return FacetsResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "projects": Array.from(value.projects).map(item => Facet_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "branches": Array.from(value.branches).map(item => Facet_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "tags": Array.from(value.tags).map(item => Facet_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): FacetsResult {
        if (this !== FacetsResult_JsonCodec .lazyInstance.value) {
            return FacetsResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new FacetsResult (
            (obj["projects"] as unknown[]).map(item => Facet_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["branches"] as unknown[]).map(item => Facet_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["tags"] as unknown[]).map(item => Facet_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return FacetsResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return FacetsResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#FacetsResult'
    public baboonTypeIdentifier() {
        return FacetsResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FacetsResult_JsonCodec())
    public static get instance(): FacetsResult_JsonCodec {
        return FacetsResult_JsonCodec.lazyInstance.value
    }
}

export class FacetsResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: FacetsResult, writer: BaboonBinWriter): void {
        if (this !== FacetsResult_UEBACodec.lazyInstance.value) {
            FacetsResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.projects).length);
            for (const item of value.projects) {
                Facet_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.branches).length);
            for (const item of value.branches) {
                Facet_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.tags).length);
            for (const item of value.tags) {
                Facet_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, Array.from(value.projects).length);
            for (const item of value.projects) {
                Facet_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.branches).length);
            for (const item of value.branches) {
                Facet_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.tags).length);
            for (const item of value.tags) {
                Facet_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): FacetsResult {
        if (this !== FacetsResult_UEBACodec .lazyInstance.value) {
            return FacetsResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const projects = Array.from({ length: BinTools.readCount(reader) }, () => Facet_UEBACodec.instance.decode(ctx, reader));
        const branches = Array.from({ length: BinTools.readCount(reader) }, () => Facet_UEBACodec.instance.decode(ctx, reader));
        const tags = Array.from({ length: BinTools.readCount(reader) }, () => Facet_UEBACodec.instance.decode(ctx, reader));
        return new FacetsResult(
            projects,
            branches,
            tags,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return FacetsResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return FacetsResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#FacetsResult'
    public baboonTypeIdentifier() {
        return FacetsResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FacetsResult_UEBACodec())
    public static get instance(): FacetsResult_UEBACodec {
        return FacetsResult_UEBACodec.lazyInstance.value
    }
}