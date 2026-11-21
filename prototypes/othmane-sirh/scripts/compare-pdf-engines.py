"""Local evaluation ONLY: accepts the generated reference corpus, never uploads files.
pip install pymupdf docling in an isolated venv. JSON files contain fictitious text.
Usage: python scripts/compare-pdf-engines.py pymupdf|docling
"""
from pathlib import Path
import json, sys, time, logging
logging.disable(logging.CRITICAL)
engine=sys.argv[1]
root=Path(__file__).resolve().parents[1]
output=root/'docs'/'benchmarks'/engine
output.mkdir(parents=True,exist_ok=True)
start=time.perf_counter()
if engine=='pymupdf':
    import pymupdf
    version=pymupdf.__version__
elif engine=='docling':
    from importlib.metadata import version as package_version
    from docling.document_converter import DocumentConverter, PdfFormatOption
    from docling.datamodel.base_models import InputFormat
    from docling.datamodel.pipeline_options import PdfPipelineOptions
    options=PdfPipelineOptions(do_ocr=False, do_table_structure=False, enable_remote_services=False)
    converter=DocumentConverter(format_options={InputFormat.PDF:PdfFormatOption(pipeline_options=options)})
    version=package_version('docling')
else: raise SystemExit('Unknown engine')
startup=(time.perf_counter()-start)*1000
metrics=[]
for pdf in sorted((root/'tests'/'fixtures'/'reference').glob('*.pdf')):
    start=time.perf_counter()
    lines=[]
    try:
        if engine=='pymupdf':
            with pymupdf.open(pdf) as doc:
                page_count=len(doc)
                for n,page in enumerate(doc):
                    for block in page.get_text('dict',sort=False)['blocks']:
                        for line in block.get('lines',[]):
                            spans=line['spans']
                            text=''.join(s['text'] for s in spans)
                            if not text.strip():continue
                            x,y,x1,y1=line['bbox']
                            lines.append(dict(text=text,page=n+1,x=x,y=page.rect.height-spans[0]['origin'][1],width=x1-x,fontSize=max(s['size'] for s in spans),fontName=spans[0]['font']))
        else:
            result=converter.convert(pdf)
            doc=result.document
            page_count=len(doc.pages)
            for item,depth in doc.iterate_items():
                text=getattr(item,'text',None)
                if not text or not getattr(item,'prov',None):continue
                p=item.prov[0]; box=p.bbox
                height=doc.pages[p.page_no].size.height
                if str(box.coord_origin).lower().endswith('topleft'):y=height-box.t
                else:y=box.t
                parts=text.splitlines()
                for i,part in enumerate(parts):
                    lines.append(dict(text=part,page=p.page_no,x=box.l,y=y-i*12,width=box.r-box.l,fontSize=11))
        elapsed=(time.perf_counter()-start)*1000
        metrics.append(dict(id=pdf.stem,ms=round(elapsed,1),lines=len(lines)))
        (output/(pdf.stem+'.json')).write_text(json.dumps(dict(lines=lines,pageCount=page_count,warnings=[]),ensure_ascii=False),encoding='utf8')
    except Exception as e:
        # No exception messages or document text in logs.
        metrics.append(dict(id=pdf.stem,error=type(e).__name__,ms=round((time.perf_counter()-start)*1000,1)))
        if engine=='docling':break
(output/'metrics.json').write_text(json.dumps(dict(engine=engine,version=version,startupMs=round(startup,1),rows=metrics),indent=2),encoding='utf8')
print(json.dumps(dict(engine=engine,version=version,startupMs=round(startup,1),rows=metrics)))
